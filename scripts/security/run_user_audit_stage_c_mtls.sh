#!/usr/bin/env bash
# Internal mTLS plan, Stage C: the REAL User and Audit services require the Gateway
# workload certificate, and the REAL Gateway presents it. Four real processes, a
# disposable synthetic CA and disposable PostgreSQL and Redis only (no broker: the event listeners just retry).
# Nothing here touches a live service, a real certificate or an owner database.
set -euo pipefail
[[ "${AETHERIS_USER_AUDIT_TLS_LAB_SYNTHETIC_ONLY:-}" == "yes" ]] || {
  echo "STAGE_C_DISPOSABLE_TLS_ONLY_REQUIRED" >&2
  exit 1
}
: "${SPRING_DATASOURCE_URL:?}" "${SPRING_DATASOURCE_USERNAME:?}" "${SPRING_DATASOURCE_PASSWORD:?}"
: "${SPRING_DATA_REDIS_PASSWORD:?}" "${SPRING_RABBITMQ_PASSWORD:?}"
command -v openssl >/dev/null
command -v keytool >/dev/null
command -v curl >/dev/null
command -v psql >/dev/null
umask 077
scratch="$(mktemp -d /tmp/aetheris-stage-c-user-audit-mtls.XXXXXXXX)"
chmod 700 "$scratch"
pids=()
cleanup() {
  for pid in "${pids[@]:-}"; do
    [[ -n "$pid" ]] && kill "$pid" 2>/dev/null || true
  done
  case "$scratch" in
    /tmp/aetheris-stage-c-user-audit-mtls.*) rm -rf -- "$scratch" ;;
    *) echo "STAGE_C_REFUSING_UNEXPECTED_CLEANUP" >&2; exit 1 ;;
  esac
}
trap cleanup EXIT

password="$(openssl rand -hex 24)"
jwt_secret="$(openssl rand -hex 24)"
gateway_spiffe='spiffe://aetheris.test/ns/security/sa/gateway'
identity_port=18082
user_port=18081
audit_port=18083
gateway_port=18080
export SPRING_RABBITMQ_USERNAME="${SPRING_RABBITMQ_USERNAME:-aetheris}"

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

new_ca ca '/CN=Aetheris Stage C Synthetic Restricted CA'
new_ca untrusted-ca '/CN=Aetheris Stage C Synthetic Untrusted CA'
issue backend '/CN=localhost' ca 'DNS:localhost' serverAuth 'digitalSignature,keyEncipherment'
issue gateway '/CN=Stage C Synthetic Gateway' ca "URI:$gateway_spiffe" clientAuth digitalSignature
issue wrong-client '/CN=Stage C Synthetic Wrong Peer' ca \
  'URI:spiffe://aetheris.test/ns/security/sa/attacker' clientAuth digitalSignature
issue untrusted-client '/CN=Stage C Synthetic Untrusted Gateway' untrusted-ca \
  "URI:$gateway_spiffe" clientAuth digitalSignature
export_p12 backend "$scratch/ca.crt"
export_p12 gateway "$scratch/ca.crt"
export_p12 wrong-client "$scratch/ca.crt"
export_p12 untrusted-client "$scratch/untrusted-ca.crt"
keytool -importcert -noprompt -alias stage-c-disposable-restricted-ca \
  -file "$scratch/ca.crt" -storetype PKCS12 -keystore "$scratch/ca-trust.p12" \
  -storepass "$password" >/dev/null 2>&1
chmod 600 "$scratch/"*.key "$scratch/"*.p12

for module in identity-service user-service audit-service gateway; do
  ./mvnw -B -ntp -q -f "$module/pom.xml" -DskipTests package
done
jar_of() { ls "$1"/target/*.jar | head -n 1; }

wait_for() { # description command...
  local what="$1"; shift
  for _ in $(seq 1 90); do
    if "$@" >/dev/null 2>&1; then return 0; fi
    sleep 2
  done
  echo "STAGE_C_TIMEOUT_WAITING_FOR_$what" >&2
  return 1
}

failures=0
check() { # label expected actual
  if [[ "$2" == "$3" ]]; then
    echo "STAGE_C_PASS $1 ($3)"
  else
    echo "STAGE_C_FAIL $1: expected $2, got $3" >&2
    failures=$((failures + 1))
  fi
}

export SPRING_DATA_REDIS_HOST=127.0.0.1 SPRING_RABBITMQ_HOST=127.0.0.1
export AETHERIS_JWT_SECRET="$jwt_secret"

# Identity stays on plain HTTP here: it only mints a real ADMIN token for the proof.
AETHERIS_SELF_REGISTRATION_ENABLED=true \
java -jar "$(jar_of identity-service)" --server.port="$identity_port" \
  > "$scratch/identity.log" 2>&1 &
pids+=("$!")
wait_for IDENTITY curl -fsS --max-time 5 "http://127.0.0.1:$identity_port/actuator/info"

# User and Audit: real TLS, client certificates required, exact Gateway SPIFFE ID.
start_backend() { # name jar port
  SERVER_SSL_KEY_STORE_PASSWORD="$password" SERVER_SSL_TRUST_STORE_PASSWORD="$password" \
  java -jar "$2" --server.port="$3" \
    --server.ssl.enabled=true \
    --server.ssl.key-store="file:$scratch/backend.p12" --server.ssl.key-store-type=PKCS12 \
    --server.ssl.trust-store="file:$scratch/ca-trust.p12" --server.ssl.trust-store-type=PKCS12 \
    --server.ssl.client-auth=need \
    --aetheris.workload.gateway-mtls-required=true \
    --aetheris.workload.gateway-spiffe-id="$gateway_spiffe" \
    > "$scratch/$1.log" 2>&1 &
  pids+=("$!")
}
start_backend user "$(jar_of user-service)" "$user_port"
start_backend audit "$(jar_of audit-service)" "$audit_port"
backend_probe() { # port
  curl -fsS --max-time 5 --cacert "$scratch/ca.crt" --cert "$scratch/gateway.crt" \
    --key "$scratch/gateway.key" "https://localhost:$1/actuator/info"
}
for entry in user:$user_port audit:$audit_port; do
  if ! wait_for "${entry%%:*}_BACKEND" backend_probe "${entry##*:}"; then
    tail -n 60 "$scratch/${entry%%:*}.log" >&2
    exit 1
  fi
done

# start_gateway <label> <profile or ""> <user uri> <audit uri> <p12 name or ""> ; sets gateway_pid
start_gateway() {
  AETHERIS_IDENTITY_URI="http://127.0.0.1:$identity_port" \
  AETHERIS_USER_URI="$3" AETHERIS_AUDIT_URI="$4" SPRING_PROFILES_ACTIVE="$2" \
  AETHERIS_GATEWAY_MTLS_KEY_STORE="${5:+$scratch/$5.p12}" \
  AETHERIS_GATEWAY_MTLS_KEY_STORE_PASSWORD="$password" \
  AETHERIS_GATEWAY_MTLS_TRUSTED_CA="$scratch/ca.crt" \
  java -jar "$(jar_of gateway)" --server.port="$gateway_port" \
    > "$scratch/gateway-$1.log" 2>&1 &
  gateway_pid="$!"
  pids+=("$gateway_pid")
}
stop_gateway() {
  kill "$gateway_pid" 2>/dev/null || true
  wait "$gateway_pid" 2>/dev/null || true
}
gateway_probe() { curl -fsS --max-time 5 "http://127.0.0.1:$gateway_port/actuator/info"; }

# A real ADMIN access token: register through the Gateway, promote that one account in
# the disposable database, then log in so the real Identity issues the token.
start_gateway token "" "https://localhost:$user_port" "https://localhost:$audit_port" ""
wait_for GATEWAY_TOKEN gateway_probe
admin_email='stage-c-admin@stage-c.invalid'
admin_password='disposable-Stage-C-password'
curl -fsS --max-time 30 -o /dev/null -X POST -H 'Content-Type: application/json' \
  --data "{\"name\":\"Stage C Admin\",\"email\":\"$admin_email\",\"password\":\"$admin_password\"}" \
  "http://127.0.0.1:$gateway_port/api/auth/register"
db_name="${SPRING_DATASOURCE_URL##*/}"
PGPASSWORD="$SPRING_DATASOURCE_PASSWORD" psql -h 127.0.0.1 -U "$SPRING_DATASOURCE_USERNAME" \
  -d "$db_name" -v ON_ERROR_STOP=1 -q \
  -c "update identity_accounts set role='ADMIN' where email='$admin_email'"
token="$(curl -fsS --max-time 30 -X POST -H 'Content-Type: application/json' \
  --data "{\"email\":\"$admin_email\",\"password\":\"$admin_password\"}" \
  "http://127.0.0.1:$gateway_port/api/auth/login" \
  | python3 -c 'import json,sys; print(json.load(sys.stdin)["accessToken"])')"
stop_gateway

direct() { # port path client-cert-name-or-empty -> HTTP status, 000 when the handshake is refused
  local args=(--cacert "$scratch/ca.crt")
  [[ -n "$3" ]] && args+=(--cert "$scratch/$3.crt" --key "$scratch/$3.key")
  curl -sS -o /dev/null -w '%{http_code}' --max-time 20 "${args[@]}" \
    -H "Authorization: Bearer $token" "https://localhost:$1$2" 2>/dev/null || true
}
for entry in "user:$user_port:/api/users" "audit:$audit_port:/api/events"; do
  IFS=: read -r name port path <<<"$entry"
  check "$name: trusted Gateway certificate with a valid ADMIN token" 200 "$(direct "$port" "$path" gateway)"
  check "$name: trusted CA but wrong SPIFFE ID is refused" 403 "$(direct "$port" "$path" wrong-client)"
  check "$name: a valid ADMIN token without a client certificate is refused" 000 "$(direct "$port" "$path" "")"
  check "$name: unrelated-CA certificate is refused" 000 "$(direct "$port" "$path" untrusted-client)"
done

via_gateway() { # path -> HTTP status
  curl -sS -o /dev/null -w '%{http_code}' --max-time 60 -H "Authorization: Bearer $token" \
    "http://127.0.0.1:$gateway_port$1" || echo curl-failed
}
user_uri="https://localhost:$user_port"
audit_uri="https://localhost:$audit_port"

start_gateway trusted user-audit-mtls "$user_uri" "$audit_uri" gateway
wait_for GATEWAY_TRUSTED gateway_probe
check "Gateway with the trusted certificate reaches User" 200 "$(via_gateway /api/users)"
check "Gateway with the trusted certificate reaches Audit" 200 "$(via_gateway /api/events)"
stop_gateway

start_gateway wrong user-audit-mtls "$user_uri" "$audit_uri" wrong-client
wait_for GATEWAY_WRONG gateway_probe
check "Gateway with the wrong SPIFFE ID is refused by User" 403 "$(via_gateway /api/users)"
stop_gateway

start_gateway untrusted user-audit-mtls "$user_uri" "$audit_uri" untrusted-client
wait_for GATEWAY_UNTRUSTED gateway_probe
check "Gateway with an unrelated-CA certificate cannot reach User" 503 "$(via_gateway /api/users)"
stop_gateway

start_gateway nocert "" "$user_uri" "$audit_uri" ""
wait_for GATEWAY_NOCERT gateway_probe
check "Gateway without a certificate cannot reach User" 503 "$(via_gateway /api/users)"
stop_gateway

start_gateway plainuri user-audit-mtls "http://localhost:$user_port" "$audit_uri" gateway
started="no"
for _ in $(seq 1 45); do
  kill -0 "$gateway_pid" 2>/dev/null || { started="exited"; break; }
  if gateway_probe >/dev/null 2>&1; then started="serving"; break; fi
  sleep 2
done
check "profile with a plain-HTTP User URI refuses to start" exited "$started"
stop_gateway

if (( failures > 0 )); then
  echo "STAGE_C_FAILED_CASES=$failures" >&2
  exit 1
fi
echo AETHERIS_STAGE_C_REAL_USER_AUDIT_GATEWAY_MTLS_FOURTEEN_CASES_PASS
