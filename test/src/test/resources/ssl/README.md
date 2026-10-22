These are public test-only keys, never deployment credentials.

- `ec.crt` / `ec.key`: self-signed P-256 certificate for localhost and unencrypted PKCS#8 key.
- `rsa.crt` / `rsa.key`: RSA-2048 certificate signed by the EC certificate, and unencrypted PKCS#8 key.
- `rsa-pkcs1.key` / `ec-sec1.key`: the same test keys in traditional PKCS#1 / SEC1 format, generated using `openssl rsa -traditional` / `openssl ec`.

The mixed-algorithm chain verifies that private key loading uses the leaf public key algorithm rather than the certificate signature algorithm. Certificates have 100-year validity to avoid routine fixture expiration. Tests do not require OpenSSL at runtime.
