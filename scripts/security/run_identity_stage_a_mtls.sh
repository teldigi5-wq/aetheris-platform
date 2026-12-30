#!/usr/bin/env bash
# Internal mTLS plan, Stage A: the REAL Identity application with client
# certificates required. Disposable synthetic CA only; nothing here touches a
# live service, a real certificate or an owner database.
set -euo pipefail
[[ "${AETHERIS_IDENTITY_TLS_LAB_SYNTHETIC_ONLY:-}" == "yes" ]] || {
  echo "STAGE_A_DISPOSABLE_TLS_ONLY_REQUIRED" >&2
  exit 1
}
command -v openssl >/dev/null
command -v keytool >/dev/null
umask 077
scratch="$(mktemp -d /tmp/aetheris-stage-a-identity-mtls.XXXXXXXX)"
chmod 700 "$scratch"
cleanup() {
  case "$scratch" in
    /tmp/aetheris-stage-a-identity-mtls.*) rm -rf -- "$scratch" ;;
    *) echo "STAGE_A_REFUSING_UNEXPECTED_CLEANUP" >&2; exit 1 ;;
  esac
}
trap cleanup EXIT
export AETHERIS_IDENTITY_TLS_LAB_PASSWORD
AETHERIS_IDENTITY_TLS_LAB_PASSWORD="$(openssl rand -hex 24)"
export AETHERIS_IDENTITY_APP_TLS_LAB_MUST_RUN=yes
export AETHERIS_IDENTITY_TLS_LAB_DISPOSABLE_MARKER=ONLY_DISPOSABLE_STAGE_A_CERTIFICATES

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

new_ca ca '/CN=Aetheris Stage A Synthetic Restricted CA'
new_ca untrusted-ca '/CN=Aetheris Stage A Synthetic Untrusted CA'
issue backend '/CN=localhost' ca 'DNS:localhost' serverAuth 'digitalSignature,keyEncipherment'
issue gateway '/CN=Stage A Synthetic Gateway Peer' ca \
  'URI:spiffe://aetheris.test/ns/security/sa/gateway' clientAuth digitalSignature
issue wrong-client '/CN=Stage A Synthetic Wrong Peer' ca \
  'URI:spiffe://aetheris.test/ns/security/sa/attacker' clientAuth digitalSignature
issue untrusted-client '/CN=Stage A Synthetic Untrusted Gateway' untrusted-ca \
  'URI:spiffe://aetheris.test/ns/security/sa/gateway' clientAuth digitalSignature

openssl verify -CAfile "$scratch/ca.crt" -purpose sslserver "$scratch/backend.crt" >/dev/null
openssl verify -CAfile "$scratch/ca.crt" -purpose sslclient "$scratch/gateway.crt" >/dev/null
openssl verify -CAfile "$scratch/ca.crt" -purpose sslclient "$scratch/wrong-client.crt" >/dev/null
if openssl verify -CAfile "$scratch/ca.crt" -purpose sslclient \
    "$scratch/untrusted-client.crt" >/dev/null 2>&1; then
  echo "STAGE_A_UNTRUSTED_CERT_UNEXPECTEDLY_TRUSTED" >&2
  exit 1
fi

export_p12() { # name cafile
  openssl pkcs12 -export -inkey "$scratch/$1.key" -in "$scratch/$1.crt" \
    -certfile "$2" -out "$scratch/$1.p12" \
    -passout env:AETHERIS_IDENTITY_TLS_LAB_PASSWORD >/dev/null 2>&1
}
export_p12 backend "$scratch/ca.crt"
export_p12 gateway "$scratch/ca.crt"
export_p12 wrong-client "$scratch/ca.crt"
export_p12 untrusted-client "$scratch/untrusted-ca.crt"
keytool -importcert -noprompt -alias stage-a-disposable-restricted-ca \
  -file "$scratch/ca.crt" -storetype PKCS12 -keystore "$scratch/ca-trust.p12" \
  -storepass:env AETHERIS_IDENTITY_TLS_LAB_PASSWORD >/dev/null 2>&1
chmod 600 "$scratch/"*.key "$scratch/"*.p12

# A skipped JUnit class must fail the job, so the report is checked below.
./mvnw -B -ntp -f identity-service/pom.xml \
  -Dtest=RealIdentityApplicationMutualTlsTest \
  -Daetheris.identity.tls.fixture="$scratch" test
python3 - <<'PY'
from pathlib import Path
from xml.etree import ElementTree as ET
p = Path('identity-service/target/surefire-reports/TEST-io.aetheris.identity.RealIdentityApplicationMutualTlsTest.xml')
assert p.exists(), 'The real-application mTLS test class was not executed'
x = ET.parse(p).getroot()
assert int(x.attrib.get('tests', 0)) == 6, 'Expected six real-application mTLS cases'
for key in ('failures', 'errors', 'skipped'):
    assert int(x.attrib.get(key, -1)) == 0, (key, x.attrib.get(key))
print('AETHERIS_STAGE_A_REAL_IDENTITY_APPLICATION_MTLS_SIX_CASES_PASS')
PY
echo AETHERIS_STAGE_A_SYNTHETIC_CA_ONLY_DEFAULT_PROFILE_UNCHANGED_PASS
