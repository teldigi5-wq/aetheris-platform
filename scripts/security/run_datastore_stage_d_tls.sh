#!/usr/bin/env bash
# Internal mTLS plan, Stage D (PostgreSQL and Redis): the REAL Identity, User, Audit and
# Gateway talk to a REAL TLS-enabled PostgreSQL and a REAL TLS-only Redis, verifying the
# server certificate. A per-run synthetic CA and disposable containers only. Nothing here
# touches a live service, a real certificate or an owner database. RabbitMQ is not part of
# this proof: its container does not start on the hosted runner, so broker TLS stays open.
set -euo pipefail
[[ "${AETHERIS_DATASTORE_TLS_LAB_SYNTHETIC_ONLY:-}" == "yes" ]] || {
  echo "STAGE_D_DISPOSABLE_TLS_ONLY_REQUIRED" >&2
  exit 1
}
command -v openssl >/dev/null
command -v curl >/dev/null
command -v psql >/dev/null
command -v docker >/dev/null
umask 077
scratch="$(mktemp -d /tmp/aetheris-stage-d-datastore-tls.XXXXXXXX)"
chmod 700 "$scratch"
pids=()
cleanup() {
  for pid in "${pids[@]:-}"; do
    [[ -n "$pid" ]] && kill "$pid" 2>/dev/null || true
  done
  docker rm -f stage-d-postgres stage-d-redis >/dev/null 2>&1 || true
  case "$scratch" in
    /tmp/aetheris-stage-d-datastore-tls.*) rm -rf -- "$scratch" ;;
    *) echo "STAGE_D_REFUSING_UNEXPECTED_CLEANUP" >&2; exit 1 ;;
  esac
}
trap cleanup EXIT

jwt_secret="$(openssl rand -hex 24)"
db_name=stage_d_disposable
db_user=stage_d_test_only
db_password="$(openssl rand -hex 16)"
redis_password="$(openssl rand -hex 16)"
pg_port=15432
redis_port=16379
identity_port=18082
user_port=18081
audit_port=18083
gateway_port=18080

# Server certificate for both datastores, issued by a restricted synthetic CA. A second,
# unrelated CA stands in for "the wrong trust anchor".
tls="$scratch/tls"; mkdir -p "$tls"; chmod 755 "$tls"
openssl req -x509 -newkey rsa:2048 -nodes -sha256 -days 1 -keyout "$tls/ca.key" -out "$tls/ca.crt" \
  -subj '/CN=Aetheris Stage D Synthetic Restricted CA' \
  -addext 'basicConstraints=critical,CA:TRUE' -addext 'keyUsage=critical,keyCertSign,cRLSign' >/dev/null 2>&1
openssl req -x509 -newkey rsa:2048 -nodes -sha256 -days 1 -keyout "$scratch/other.key" -out "$scratch/other-ca.crt" \
  -subj '/CN=Aetheris Stage D Synthetic Unrelated CA' \
  -addext 'basicConstraints=critical,CA:TRUE' -addext 'keyUsage=critical,keyCertSign,cRLSign' >/dev/null 2>&1
openssl req -new -newkey rsa:2048 -nodes -sha256 -keyout "$tls/server.key" -out "$scratch/server.csr" \
  -subj '/CN=localhost' >/dev/null 2>&1
printf 'basicConstraints=critical,CA:FALSE\nsubjectAltName=DNS:localhost\nextendedKeyUsage=serverAuth\nkeyUsage=digitalSignature,keyEncipherment\n' > "$scratch/server.ext"
openssl x509 -req -sha256 -days 1 -in "$scratch/server.csr" -CA "$tls/ca.crt" -CAkey "$tls/ca.key" \
  -CAcreateserial -extfile "$scratch/server.ext" -out "$tls/server.crt" >/dev/null 2>&1
rm -f "$tls/ca.key"

# PostgreSQL with ssl=on. The key must belong to the postgres user with mode 0600, so the
# entrypoint installs it before handing over to the normal image entrypoint.
docker run -d --name stage-d-postgres -p "127.0.0.1:$pg_port:5432" \
  -e POSTGRES_DB="$db_name" -e POSTGRES_USER="$db_user" -e POSTGRES_PASSWORD="$db_password" \
  -v "$tls:/certs:ro" --entrypoint bash postgres:16 -c '
    install -m 600 -o postgres -g postgres /certs/server.key /var/lib/postgresql/server.key &&
    install -m 644 -o postgres -g postgres /certs/server.crt /var/lib/postgresql/server.crt &&
    exec docker-entrypoint.sh postgres -c ssl=on \
      -c ssl_cert_file=/var/lib/postgresql/server.crt -c ssl_key_file=/var/lib/postgresql/server.key' >/dev/null

# Redis that only speaks TLS (plain port disabled) and requires a password.
docker run -d --name stage-d-redis -p "127.0.0.1:$redis_port:6379" --user "$(id -u):$(id -g)" \
  -v "$tls:/tls:ro" redis:7.4-alpine redis-server --port 0 --tls-port 6379 \
  --tls-cert-file /tls/server.crt --tls-key-file /tls/server.key --tls-ca-cert-file /tls/ca.crt \
  --tls-auth-clients no --requirepass "$redis_password" >/dev/null

wait_for() { # description command...
  local what="$1"; shift
  for _ in $(seq 1 90); do
    if "$@" >/dev/null 2>&1; then return 0; fi
    sleep 2
  done
  echo "STAGE_D_TIMEOUT_WAITING_FOR_$what" >&2
  return 1
}
psql_tls() { # extra psql args
  PGPASSWORD="$db_password" PGSSLMODE=verify-full PGSSLROOTCERT="$tls/ca.crt" \
    psql -h localhost -p "$pg_port" -U "$db_user" -d "$db_name" -v ON_ERROR_STOP=1 -q "$@"
}
redis_tls_ping() {
  docker exec stage-d-redis redis-cli --tls --cacert /tls/ca.crt -p 6379 -a "$redis_password" ping 2>/dev/null | grep -q PONG
}
wait_for POSTGRES psql_tls -c 'select 1'
wait_for REDIS redis_tls_ping

for module in identity-service user-service audit-service gateway; do
  ./mvnw -B -ntp -q -f "$module/pom.xml" -DskipTests package
done
jar_of() { ls "$1"/target/*.jar | head -n 1; }

failures=0
check() { # label expected actual
  if [[ "$2" == "$3" ]]; then
    echo "STAGE_D_PASS $1 ($3)"
  else
    echo "STAGE_D_FAIL $1: expected $2, got $3" >&2
    failures=$((failures + 1))
  fi
}

good_url="jdbc:postgresql://localhost:$pg_port/$db_name?sslmode=verify-full&sslrootcert=$tls/ca.crt"
wrong_ca_url="jdbc:postgresql://localhost:$pg_port/$db_name?sslmode=verify-full&sslrootcert=$scratch/other-ca.crt"
unverified_url="jdbc:postgresql://localhost:$pg_port/$db_name"

# service_env_run <jar> <port> <datasource url> <datastore CA> -> starts in the background, sets last_pid
run_service() {
  SPRING_DATASOURCE_URL="$3" SPRING_DATASOURCE_USERNAME="$db_user" SPRING_DATASOURCE_PASSWORD="$db_password" \
  SPRING_DATA_REDIS_HOST=localhost SPRING_DATA_REDIS_PORT="$redis_port" SPRING_DATA_REDIS_PASSWORD="$redis_password" \
  SPRING_RABBITMQ_HOST=127.0.0.1 SPRING_RABBITMQ_USERNAME=aetheris SPRING_RABBITMQ_PASSWORD=unused-disposable \
  AETHERIS_JWT_SECRET="$jwt_secret" AETHERIS_SELF_REGISTRATION_ENABLED=true \
  AETHERIS_IDENTITY_URI="http://127.0.0.1:$identity_port" \
  AETHERIS_USER_URI="http://127.0.0.1:$user_port" AETHERIS_AUDIT_URI="http://127.0.0.1:$audit_port" \
  SPRING_PROFILES_ACTIVE=datastore-tls AETHERIS_DATASTORE_CA="$4" \
  java -jar "$1" --server.port="$2" > "$scratch/svc-$2-$RANDOM.log" 2>&1 &
  last_pid="$!"
  pids+=("$last_pid")
}
http_ok() { curl -fsS --max-time 5 "$1" >/dev/null; }

run_service "$(jar_of identity-service)" "$identity_port" "$good_url" "$tls/ca.crt"
wait_for IDENTITY http_ok "http://127.0.0.1:$identity_port/actuator/info"
run_service "$(jar_of user-service)" "$user_port" "$good_url" "$tls/ca.crt"
run_service "$(jar_of audit-service)" "$audit_port" "$good_url" "$tls/ca.crt"
wait_for USER http_ok "http://127.0.0.1:$user_port/actuator/info"
wait_for AUDIT http_ok "http://127.0.0.1:$audit_port/actuator/info"
run_service "$(jar_of gateway)" "$gateway_port" "$good_url" "$tls/ca.crt"
wait_for GATEWAY http_ok "http://127.0.0.1:$gateway_port/actuator/info"

# A real ADMIN token through the real stack, every hop on TLS datastores.
admin_email='stage-d-admin@stage-d.invalid'
admin_password='disposable-Stage-D-password'
curl -fsS --max-time 30 -o /dev/null -X POST -H 'Content-Type: application/json' \
  --data "{\"name\":\"Stage D Admin\",\"email\":\"$admin_email\",\"password\":\"$admin_password\"}" \
  "http://127.0.0.1:$gateway_port/api/auth/register"
psql_tls -c "update identity_accounts set role='ADMIN' where email='$admin_email'"
token="$(curl -fsS --max-time 30 -X POST -H 'Content-Type: application/json' \
  --data "{\"email\":\"$admin_email\",\"password\":\"$admin_password\"}" \
  "http://127.0.0.1:$gateway_port/api/auth/login" \
  | python3 -c 'import json,sys; print(json.load(sys.stdin)["accessToken"])')"

status_of() { # method url [token]
  local args=()
  [[ -n "${3:-}" ]] && args=(-H "Authorization: Bearer $3")
  curl -sS -o /dev/null -w '%{http_code}' --max-time 60 "${args[@]}" "$2" || echo curl-failed
}
bad_login() {
  curl -sS -o /dev/null -w '%{http_code}' --max-time 40 -X POST -H 'Content-Type: application/json' \
    --data '{"email":"nobody@stage-d.invalid","password":"not-a-real-password"}' \
    "http://127.0.0.1:$1/api/auth/login" || echo curl-failed
}
check "TLS datastores: bad login reaches Identity through the Gateway" 401 "$(bad_login "$gateway_port")"
check "TLS datastores: Gateway reaches User with the ADMIN token" 200 "$(status_of GET "http://127.0.0.1:$gateway_port/api/users" "$token")"
check "TLS datastores: Gateway reaches Audit with the ADMIN token" 200 "$(status_of GET "http://127.0.0.1:$gateway_port/api/events" "$token")"

# exit_or_serve <label-port> ... -> "exited" or "serving" for a service that should not start
outcome_of_start() { # jar port url ca
  run_service "$1" "$2" "$3" "$4"
  local pid="$last_pid" result="still-starting"
  for _ in $(seq 1 60); do
    kill -0 "$pid" 2>/dev/null || { result="exited"; break; }
    if http_ok "http://127.0.0.1:$2/actuator/info"; then result="serving"; break; fi
    sleep 2
  done
  kill "$pid" 2>/dev/null || true
  wait "$pid" 2>/dev/null || true
  echo "$result"
}
check "Identity with the profile and an unverified PostgreSQL URL refuses to start" exited \
  "$(outcome_of_start "$(jar_of identity-service)" 18092 "$unverified_url" "$tls/ca.crt")"
check "Identity with the profile and the wrong PostgreSQL root certificate refuses to start" exited \
  "$(outcome_of_start "$(jar_of identity-service)" 18092 "$wrong_ca_url" "$tls/ca.crt")"

# Gateway whose Redis trust anchor is wrong: the session-cutoff lookup fails closed.
run_service "$(jar_of gateway)" 18090 "$good_url" "$scratch/other-ca.crt"
wrong_redis_pid="$last_pid"
wait_for GATEWAY_WRONG_REDIS_CA http_ok "http://127.0.0.1:18090/actuator/info"
check "Gateway with the wrong Redis root certificate fails closed" 503 \
  "$(status_of GET "http://127.0.0.1:18090/api/users" "$token")"
kill "$wrong_redis_pid" 2>/dev/null || true

if (( failures > 0 )); then
  echo "STAGE_D_FAILED_CASES=$failures" >&2
  exit 1
fi
echo AETHERIS_STAGE_D_REAL_POSTGRES_REDIS_TLS_SIX_CASES_PASS
