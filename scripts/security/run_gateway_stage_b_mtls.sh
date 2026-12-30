#!/usr/bin/env bash
# Internal mTLS plan, Stage B: the REAL Gateway presents its own SPIFFE
# certificate to the REAL Identity service. Two real processes, a disposable
# synthetic CA and disposable PostgreSQL/Redis only. Nothing here touches a
# live service, a real certificate or an owner database.
set -euo pipefail
[[ "${AETHERIS_GATEWAY_TLS_LAB_SYNTHETIC_ONLY:-}" == "yes" ]] || {
  echo "STAGE_B_DISPOSABLE_TLS_ONLY_REQUIRED" >&2
  exit 1
}
: "${SPRING_DATASOURCE_URL:?}" "${SPRING_DATASOURCE_USERNAME:?}" "${SPRING_DATASOURCE_PASSWORD:?}"
: "${SPRING_DATA_REDIS_PASSWORD:?}"
command -v openssl >/dev/null
command -v keytool >/dev/null
command -v curl >/dev/null
umask 077
scratch="$(mktemp -d /tmp/aetheris-stage-b-gateway-mtls.XXXXXXXX)"
chmod 700 "$scratch"
pids=()
cleanup() {
  for pid in "${pids[@]:-}"; do
    [[ -n "$pid" ]] && kill "$pid" 2>/dev/null || true
  done
  case "$scratch" in
    /tmp/aetheris-stage-b-gateway-mtls.*) rm -rf -- "$scratch" ;;
    *) echo "STAGE_B_REFUSING_UNEXPECTED_CLEANUP" >&2; exit 1 ;;
  esac
}
trap cleanup EXIT

password="$(openssl rand -hex 24)"
jwt_secret="$(openssl rand -hex 24)"
gateway_spiffe='spiffe://aetheris.test/ns/security/sa/gateway'
identity_port=18443
gateway_port=18080

new_ca() { # name subject
  openssl req -x509 -newkey rsa:2048 -nodes -sha256 -days 1 \
    -keyout "$scratch/$1.key" -out "$scratch/$1.crt" -subj "$2" \
    -addext 'basicConstraints=critical,CA:TRUE' \
    -addext 'keyUsage=critical,keyCertSign,cRLSign' >/dev/null 2>&1
}
issue() { # name subject ca san eku keyusage
  openssl req -new -newkey rsa:2048 -nodes -sha256 \
    -keyout "$scratch/$1.key" -out "$scratch/$1.csr" -subj "$2" >/dev/null 2>&1
  printf 'basicConstraints=critical,CA:FALSE\nsubjectAltName=%s\nextendedKeyUsage=%s\nkeyUsage=%s\n' \
    "$4" "$5" "$6" > "$scratch/$1.ext"
  openssl x509 -req -sha256 -days 1 -in "$scratch/$1.csr" \
    -CA "$scratch/$3.crt" -CAkey "$scratch/$3.key" -CAcreateserial \
    -extfile "$scratch/$1.ext" -out "$scratch/$1.crt" >/dev/null 2>&1
}
export_p12() { # name cafile
  openssl pkcs12 -export -inkey "$scratch/$1.key" -in "$scratch/$1.crt" \
    -certfile "$2" -out "$scratch/$1.p12" -passout "pass:$password" >/dev/null 2>&1
}

new_ca ca '/CN=Aetheris Stage B Synthetic Restricted CA'
new_ca untrusted-ca '/CN=Aetheris Stage B Synthetic Untrusted CA'
issue backend '/CN=localhost' ca 'DNS:localhost' serverAuth 'digitalSignature,keyEncipherment'
issue gateway '/CN=Stage B Synthetic Gateway' ca "URI:$gateway_spiffe" clientAuth digitalSignature
issue wrong-client '/CN=Stage B Synthetic Wrong Peer' ca \
  'URI:spiffe://aetheris.test/ns/security/sa/attacker' clientAuth digitalSignature
issue untrusted-client '/CN=Stage B Synthetic Untrusted Gateway' untrusted-ca \
  "URI:$gateway_spiffe" clientAuth digitalSignature
export_p12 backend "$scratch/ca.crt"
export_p12 gateway "$scratch/ca.crt"
export_p12 wrong-client "$scratch/ca.crt"
export_p12 untrusted-client "$scratch/untrusted-ca.crt"
keytool -importcert -noprompt -alias stage-b-disposable-restricted-ca \
  -file "$scratch/ca.crt" -storetype PKCS12 -keystore "$scratch/ca-trust.p12" \
  -storepass "$password" >/dev/null 2>&1
chmod 600 "$scratch/"*.key "$scratch/"*.p12

./mvnw -B -ntp -q -f identity-service/pom.xml -DskipTests package
./mvnw -B -ntp -q -f gateway/pom.xml -DskipTests package
identity_jar="$(ls identity-service/target/*.jar | head -n 1)"
gateway_jar="$(ls gateway/target/*.jar | head -n 1)"

wait_for() { # description command...
  local what="$1"; shift
  for _ in $(seq 1 90); do
    if "$@" >/dev/null 2>&1; then return 0; fi
    sleep 2
  done
  echo "STAGE_B_TIMEOUT_WAITING_FOR_$what" >&2
  return 1
}

# Real Identity: TLS, client certificates required, exact Gateway SPIFFE ID,
# and the workload policy applied to every request (Stage A).
SERVER_SSL_KEY_STORE_PASSWORD="$password" SERVER_SSL_TRUST_STORE_PASSWORD="$password" \
SPRING_DATA_REDIS_HOST=127.0.0.1 AETHERIS_JWT_SECRET="$jwt_secret" \
java -jar "$identity_jar" \
  --server.port="$identity_port" \
  --server.ssl.enabled=true \
  --server.ssl.key-store="file:$scratch/backend.p12" --server.ssl.key-store-type=PKCS12 \
  --server.ssl.trust-store="file:$scratch/ca-trust.p12" --server.ssl.trust-store-type=PKCS12 \
  --server.ssl.client-auth=need \
  --aetheris.runtime-exchange.gateway-mtls-required=true \
  --aetheris.runtime-exchange.gateway-spiffe-id="$gateway_spiffe" \
  --aetheris.runtime-exchange.enforce-gateway-workload-on-all-requests=true \
  > "$scratch/identity.log" 2>&1 &
pids+=("$!")
identity_pid="$!"
identity_probe() {
  curl -fsS --max-time 5 --cacert "$scratch/ca.crt" --cert "$scratch/gateway.crt" \
    --key "$scratch/gateway.key" "https://localhost:$identity_port/actuator/info"
}
if ! wait_for IDENTITY identity_probe; then
  tail -n 60 "$scratch/identity.log" >&2
  exit 1
fi

failures=0
check() { # label expected actual
  if [[ "$2" == "$3" ]]; then
    echo "STAGE_B_PASS $1 ($3)"
  else
    echo "STAGE_B_FAIL $1: expected $2, got $3" >&2
    failures=$((failures + 1))
  fi
}

login_through_gateway() {
  curl -sS -o "$scratch/login-body" -w '%{http_code}' --max-time 40 -X POST \
    -H 'Content-Type: application/json' \
    --data '{"email":"nobody@stage-b.invalid","password":"not-a-real-password"}' \
    "http://127.0.0.1:$gateway_port/api/auth/login" || echo curl-failed
}

# start_gateway <label> <profile or ""> <identity uri> <p12 name or ""> ; sets gateway_pid
start_gateway() {
  local profile="$2" uri="$3" p12="$4"
  AETHERIS_IDENTITY_URI="$uri" AETHERIS_JWT_SECRET="$jwt_secret" \
  SPRING_DATA_REDIS_HOST=127.0.0.1 SPRING_PROFILES_ACTIVE="$profile" \
  AETHERIS_GATEWAY_MTLS_KEY_STORE="${p12:+$scratch/$p12.p12}" \
  AETHERIS_GATEWAY_MTLS_KEY_STORE_PASSWORD="$password" \
  AETHERIS_GATEWAY_MTLS_TRUSTED_CA="$scratch/ca.crt" \
  java -jar "$gateway_jar" --server.port="$gateway_port" \
    > "$scratch/gateway-$1.log" 2>&1 &
  gateway_pid="$!"
  pids+=("$gateway_pid")
}
stop_gateway() {
  kill "$gateway_pid" 2>/dev/null || true
  wait "$gateway_pid" 2>/dev/null || true
}
gateway_probe() { curl -fsS --max-time 5 "http://127.0.0.1:$gateway_port/actuator/info"; }

identity_uri="https://localhost:$identity_port"

# 1. Gateway with the trusted workload certificate: the login reaches the real
#    Identity over mutual TLS, which answers the bad credentials with 401.
start_gateway trusted identity-mtls "$identity_uri" gateway
wait_for GATEWAY_TRUSTED gateway_probe
check "trusted Gateway certificate reaches Identity" 401 "$(login_through_gateway)"
stop_gateway

# 2. Trusted CA but the wrong SPIFFE ID: the handshake succeeds and Identity's
#    workload policy refuses the request with 403, passed through the Gateway.
start_gateway wrong identity-mtls "$identity_uri" wrong-client
wait_for GATEWAY_WRONG gateway_probe
check "wrong SPIFFE ID is refused by Identity" 403 "$(login_through_gateway)"
stop_gateway

# 3. Certificate from an unrelated CA: the handshake is refused, so the Gateway
#    falls back to 503.
start_gateway untrusted identity-mtls "$identity_uri" untrusted-client
wait_for GATEWAY_UNTRUSTED gateway_probe
check "unrelated-CA certificate cannot reach Identity" 503 "$(login_through_gateway)"
stop_gateway

# 4. Default profile pointed at the TLS Identity, no client certificate: refused.
start_gateway nocert "" "$identity_uri" ""
wait_for GATEWAY_NOCERT gateway_probe
check "Gateway without a certificate is refused" 503 "$(login_through_gateway)"
stop_gateway

# 5. The profile with a plain-HTTP Identity URI must refuse to start.
start_gateway plainuri identity-mtls "http://localhost:$identity_port" gateway
started="no"
for _ in $(seq 1 45); do
  kill -0 "$gateway_pid" 2>/dev/null || { started="exited"; break; }
  if gateway_probe >/dev/null 2>&1; then started="serving"; break; fi
  sleep 2
done
check "profile with a plain-HTTP Identity URI refuses to start" exited "$started"
stop_gateway

if (( failures > 0 )); then
  echo "STAGE_B_FAILED_CASES=$failures" >&2
  exit 1
fi
echo AETHERIS_STAGE_B_REAL_GATEWAY_TO_REAL_IDENTITY_MTLS_FIVE_CASES_PASS
