These are public test-only keys, never deployment credentials.

- `ec.crt` / `ec.key`: self-signed P-256 certificate for localhost and unencrypted PKCS#8 key.
- `rsa.crt` / `rsa.key`: RSA-2048 certificate signed by the EC certificate, and unencrypted PKCS#8 key.
- `rsa-pkcs1.key` / `ec-sec1.key`: the same test keys in traditional PKCS#1 / SEC1 format, generated using `openssl rsa -traditional` / `openssl ec`.
- `ed25519.crt` / `ed25519.key`: a self-signed Ed25519 certificate and unencrypted PKCS#8 key used to verify rejection of unsupported leaf algorithms without depending on the host OpenSSL version.
- `quic-ca.crt`: a separate public test-only CA. `quic-server.crt` / `quic-server.key` have `DNS:localhost` and `IP:127.0.0.1`; `quic-wrong-server.crt` / `quic-wrong-server.key` are signed by the same CA but only have `DNS:quic-wrong.test` and `IP:192.0.2.1`.

The mixed-algorithm chain verifies that private key loading uses the leaf public key algorithm rather than the certificate signature algorithm. Certificates use long validity periods to avoid routine fixture expiration. Only tests that exercise OpenSSL auto-sign require OpenSSL at runtime.
