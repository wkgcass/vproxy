package io.vproxy.component.ssl;

import java.io.ByteArrayOutputStream;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.spec.InvalidKeySpecException;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.Arrays;
import java.util.Base64;

final class PemPrivateKey {
    private PemPrivateKey() {
    }

    static PrivateKey parse(String pem, PublicKey publicKey) throws Exception {
        String text = pem.trim();
        String type;
        if (text.startsWith("-----BEGIN RSA PRIVATE KEY-----")) {
            type = "RSA PRIVATE KEY";
        } else if (text.startsWith("-----BEGIN EC PRIVATE KEY-----")) {
            type = "EC PRIVATE KEY";
        } else {
            type = "PRIVATE KEY";
        }
        String begin = "-----BEGIN " + type + "-----";
        String end = "-----END " + type + "-----";
        if (!text.startsWith(begin) || !text.endsWith(end)) {
            throw new InvalidKeySpecException("expected an unencrypted PKCS#8, PKCS#1 RSA, or SEC1 EC PEM private key");
        }
        byte[] key;
        try {
            key = Base64.getDecoder().decode(text.substring(begin.length(), text.length() - end.length()).replaceAll("\\s", ""));
        } catch (IllegalArgumentException e) {
            throw new InvalidKeySpecException("invalid or encrypted PEM private key", e);
        }
        String algorithm = publicKey.getAlgorithm();
        if (!type.equals("PRIVATE KEY")) {
            String expected = type.equals("RSA PRIVATE KEY") ? "RSA" : "EC";
            if (!expected.equals(algorithm)) {
                throw new InvalidKeySpecException("private key type does not match certificate public key algorithm");
            }
            // SubjectPublicKeyInfo contains the AlgorithmIdentifier required by PKCS#8.
            // For EC this also supplies the curve when SEC1 omits its optional parameters.
            var spki = new DerReader(publicKey.getEncoded()).sequence();
            byte[] algorithmIdentifier = spki.read(0x30);
            if (expected.equals("EC")) {
                var identifier = new DerReader(algorithmIdentifier).sequence();
                identifier.read(0x06); // id-ecPublicKey
                byte[] curve = identifier.read(0x06); // named curve
                var sec1 = new DerReader(key).sequence();
                if (!Arrays.equals(sec1.read(0x02), new byte[]{2, 1, 1})) {
                    throw new InvalidKeySpecException("unsupported SEC1 version");
                }
                sec1.read(0x04); // private scalar; KeyFactory validates its encoding
                if (sec1.hasTag(0xa0)) {
                    var parameters = new DerReader(sec1.read(0xa0)).contents(0xa0);
                    if (!Arrays.equals(parameters.read(0x06), curve) || parameters.remaining()) {
                        throw new InvalidKeySpecException("EC private key curve does not match certificate");
                    }
                }
                if (sec1.hasTag(0xa1)) {
                    sec1.read(0xa1); // optional public key
                }
                if (sec1.remaining()) {
                    throw new InvalidKeySpecException("unexpected SEC1 fields");
                }
            }
            key = der(0x30, new byte[]{2, 1, 0}, algorithmIdentifier, der(0x04, key));
        }
        return KeyFactory.getInstance(algorithm).generatePrivate(new PKCS8EncodedKeySpec(key));
    }

    private static byte[] der(int tag, byte[]... parts) {
        var body = new ByteArrayOutputStream();
        for (byte[] part : parts) body.writeBytes(part);
        byte[] value = body.toByteArray();
        var result = new ByteArrayOutputStream();
        result.write(tag);
        if (value.length < 128) {
            result.write(value.length);
        } else {
            int count = (32 - Integer.numberOfLeadingZeros(value.length) + 7) / 8;
            result.write(0x80 | count);
            for (int i = count - 1; i >= 0; --i) result.write(value.length >>> (8 * i));
        }
        result.writeBytes(value);
        return result.toByteArray();
    }

    private static final class DerReader {
        private final byte[] data;
        private int offset;
        private int valueOffset;

        private DerReader(byte[] data) {
            this.data = data;
        }

        boolean remaining() {
            return offset < data.length;
        }

        boolean hasTag(int tag) {
            return remaining() && (data[offset] & 0xff) == tag;
        }

        DerReader sequence() throws InvalidKeySpecException {
            return contents(0x30);
        }

        DerReader contents(int tag) throws InvalidKeySpecException {
            read(tag);
            if (remaining()) throw new InvalidKeySpecException("trailing DER data");
            return new DerReader(Arrays.copyOfRange(data, valueOffset, offset));
        }

        byte[] read(int tag) throws InvalidKeySpecException {
            int start = offset;
            if (!hasTag(tag) || data.length - offset < 2) {
                throw new InvalidKeySpecException("invalid DER tag or truncated private key");
            }
            ++offset;
            int length = data[offset++] & 0xff;
            if (length >= 128) {
                int count = length & 0x7f;
                if (count == 0 || count > 4 || count > data.length - offset || data[offset] == 0) {
                    throw new InvalidKeySpecException("invalid DER length");
                }
                long size = 0;
                for (int i = 0; i < count; ++i) size = (size << 8) | (data[offset++] & 0xff);
                if (size < 128 || size > data.length - offset) throw new InvalidKeySpecException("invalid DER length");
                length = (int) size;
            }
            if (length > data.length - offset) throw new InvalidKeySpecException("truncated DER value");
            valueOffset = offset;
            offset += length;
            return Arrays.copyOfRange(data, start, offset);
        }
    }
}
