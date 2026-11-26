package com.example.vehiclespeed.adb;

import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.security.KeyFactory;
import java.security.KeyStore;
import java.security.Signature;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.interfaces.RSAPrivateKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.Base64;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/**
 * 内置 ADB 自提权专用密钥（v1.48/v1.49）。
 *
 * 硬编码 RSA-2048 私钥（PKCS#8 DER 的 base64）。首次连接车机 adbd 时：
 *   AUTH token -> 本类签名 -> adbd 弹「允许 USB 调试」授权框 -> 用户点允许
 *   -> 公钥写入车机 /data/misc/adb/adb_keys -> 此后签名直接通过（免弹窗，
 *   且卸载重装 App、清数据都不影响——密钥与本工程绑定，不随 App 存储变化）。
 *
 * 公钥编码 = AOSP system/core/libcrypto_utils/android_pubkey.c 的 RSAPublicKey：
 *   u32 len(=64) | u32 n0inv | u8 modulus[256] LE | u8 rr[256] LE | u32 exponent
 * 共 524 字节小端结构，base64 后加 " name" 与结尾 NUL 作为 AUTH PUBLICKEY 载荷
 * （与 adb 客户端 send_auth_publickey 的 key.size()+1 行为一致）。
 *   n0inv = -n^-1 mod 2^32 = 2^32 - (n mod 2^32)^-1 mod 2^32
 *   rr    = (2^2048)^2 mod n = 2^4096 mod n
 *
 * v1.49 新增：同一密钥对的自签 X.509 证书（CN=vsapp，openssl 签发，10 年），
 * 用于 ADB STLS 升级（Android 11+ adbd secure 模式）的 TLS 客户端认证——
 * 与 carhelper 同款结构：TLS 客户端证书 + 信任一切 TrustManager + 协议层 AUTH 照走。
 */
public final class AdbKeys {

    private static final String PKCS8_B64 =
            "MIIEvgIBADANBgkqhkiG9w0BAQEFAASCBKgwggSkAgEAAoIBAQChjwX/QfsUmv/NUUUqfk1c7aWZxsvxT3YtR3yUTN7BX8xu" +
            "P7t8FlmQK0aHULXOarXSF3p5SdnaxeoNe74sftw7Eba5knom5Fbwvqdopb67haw1yX45uHxn5gZ1+wTBQCXugx/TbX2Xo1Xl" +
            "9IQzplM4U1xaL8tBMF6suT/rEXul2JTTY73dyYcLAxsHWsfKw3yCiZz0HValM+J2cIUr3HLBqUNCtKvUr5qcnd3L8n4YVvbV" +
            "e0Pe+syYPsSMpy0ftXyfZETaDHf2azX7rKPmj8odhvzGsd1O9flvG9Bx2UcTAvxE9qORimslerZzs8mgfiDRTK4hKSi2R0eh" +
            "VhBGwKa3AgMBAAECggEAFIUZ+eXjgiZ9vxJHerI4GUmF8xYw6SFynSWrSRrKYD1OteIaahRco9cbSiySKvmaxmh9AdLDfOoO" +
            "ZFAHQ5eJWWdSkhdstGvkLwfIM555r0+3I83H3oT0KC4rO+j6HaGML9Mvw6bwgMYaLu7zq6vAfjL4U+wmIM2H+OA+ohjCX7oC" +
            "yZbAJpAUpnk1BtmWRv1Xnl5zqFsTQY9UFVm28mV3OJGIwHAySUK7IvoppZ6uC5bS+HCUrDYrDmN5BGL8Lffj1VgijTDukCIO" +
            "YztmqcC+LcV7r/GqphAbrBUIcq8XyDrlNYZGP5JAfTbjMJFzq3G//AhVZ1+rFIPCwuFLOKFdYQKBgQDYlQglLcG8XHN6+8w5" +
            "Fa6saEvKmaY/1Xy3EQjzhRckUAWwLfgZJDHN3tlMfY5o8UkKJp6/l0rrZ66IoQ82noGndTibO0vzyeb2KNS13JYg4XkjunrJ" +
            "fjdGSQOKwG7xENSpUrIP7cHc2DzCsguIQXl2jQBsV2IH0iXC9s95uFCSzQKBgQC+9lhYL5e/KaULrxcSkI6FMY0bF/OYVF9I" +
            "xseDgEDjuZTFlKVco8oO/s3l03xzUHwR22hajXlIQvA0yiH4sI/q5qKAPtBkpgoD39QO2WbHqmlUBYfSAlv8dihfCxwFVGXC" +
            "wbEV2904kyKhOnDj2Z+P4tumy3eVYiMERwCuHdvHkwKBgQCbExKS9FFMmnHBNDuFACZiogbqmNt1x1mWBqd/HeN1B6sa+78x" +
            "2T2j55V1dE0cjO88SmzOR/jH1yQcBh5LgHDbQ051r55xfzZVOOUdFkWUY30GfQZf8XSIac0Ucza8es2aM3D1gMqXY2kWCr/B" +
            "HwhmPw13hZXWfby1/VyPDc77XQKBgQCuyybKcaXg4Oml7DqeT5tk55pVdnMOuAwPvYPaJoc+6xv2Tr2eMn49g5ZMDG0Z0E4A" +
            "umimmmCteDgO2gaGcHcLeNi9ssFln2YDbdnZTb36fU20Duvnmyk/yZfih3S6nCoZPtotO/ceVe+YzLmQlh6rwed0oUFwh0eu" +
            "Hp/MwJ/v6QKBgA9Dog7l4VsqTmtZMxS+H7dNIpA/dzhpps4OJf5pzH/YStNSsAV7je0qRBsc0dCgAOX+rjbohKAg81IxOlCV" +
            "laePy2+fuws6Xk7mGb+nwUbhN8FsKydWq/RP4n5A8wntKyaNZr9FYElpdVITCa4OMxz0o9P6YjPzKlH5nzvl/D17";

    /** 自签 X.509 证书（CN=vsapp，2026-2036，DER 的 base64），与上面私钥同一密钥对 */
    private static final String CERT_B64 =
            "MIIDATCCAemgAwIBAgIUc6zypHHRLXdBNS1DsVLayyW6Da0wDQYJKoZIhvcNAQELBQAwEDEOMAwGA1UEAwwFdnNhcHAwHhcN" +
            "MjYxMDAyMTIyMDU5WhcNMzYwOTI5MTIyMDU5WjAQMQ4wDAYDVQQDDAV2c2FwcDCCASIwDQYJKoZIhvcNAQEBBQADggEPADCC" +
            "AQoCggEBAKGPBf9B+xSa/81RRSp+TVztpZnGy/FPdi1HfJRM3sFfzG4/u3wWWZArRodQtc5qtdIXenlJ2drF6g17vix+3Ds" +
            "RtrmSeibkVvC+p2ilvruFrDXJfjm4fGfmBnX7BMFAJe6DH9NtfZejVeX0hDOmUzhTXFovy0EwXqy5P+sRe6XYlNNjvd3Jhw" +
            "sDGwdax8rDfIKJnPQdVqUz4nZwhSvccsGpQ0K0q9Svmpyd3cvyfhhW9tV7Q976zJg+xIynLR+1fJ9kRNoMd/ZrNfuso+aPy" +
            "h2G/Max3U71+W8b0HHZRxMC/ET2o5GKayV6tnOzyaB+INFMriEpKLZHR6FWEEbAprcCAwEAAaNTMFEwHQYDVR0OBBYEFPPSy" +
            "TnuE+gzlgMYqQz5xNvdOTlaMB8GA1UdIwQYMBaAFPPSyTnuE+gzlgMYqQz5xNvdOTlaMA8GA1UdEwEB/wQFMAMBAf8wDQYJK" +
            "oZIhvcNAQELBQADggEBAJ8dej3qOdvrzHdSoV/efBRiIMrVgQkI5VsDiFSP37aALmST7idUz5a8RO/FX49lF189Rx3fANR4" +
            "ghIrlNQMYM/jB9iCuMp0h/CUQpXYQt+y9k3/nxue3S4IdLsiZi+5zZbWCPiLHp7M/2OU4p38P3giDpZtZhx9rwGpE2sTQbi+" +
            "G513Id6fmw/EJtUYerJRXwg2LJv7pB8PJ0Fr7OEVBxHzEldMEVrz3gVROnjBPIWmAgeHgeHqhDpqv7FMwrYZsENfQk0u8/f" +
            "ilC9c+yqFtntoI2cY+eJZTqdf5Mfbyze6kdfCT/pXOszagowgoIFrJ+yIAg5mAaEKIuVWHS63VOA=";

    private static volatile RSAPrivateKey cached;
    private static volatile SSLContext tlsCtx;

    private AdbKeys() {
    }

    /**
     * 注意类型必须是 RSAPrivateKey（基础接口）而不是 RSAPrivateCrtKey：
     * Android 的 Conscrypt 返回 OpenSSLRSAPrivateKey，不实现 CRT 子接口，
     * 强转会在真机上抛 ClassCastException（桌面 JVM 才返回 CRT 实现）。
     * 本类只用 modulus/publicExponent，CRT 专属参数（p/q/dP/dQ/qInv）完全不需要。
     */
    private static RSAPrivateKey key() throws Exception {
        RSAPrivateKey k = cached;
        if (k == null) {
            synchronized (AdbKeys.class) {
                if (cached == null) {
                    byte[] der = Base64.getDecoder().decode(PKCS8_B64);
                    cached = (RSAPrivateKey) KeyFactory.getInstance("RSA")
                            .generatePrivate(new PKCS8EncodedKeySpec(der));
                }
                k = cached;
            }
        }
        return k;
    }

    /** AUTH SIGNATURE 载荷：对 20 字节 token 做 SHA1withRSA（PKCS#1 v1.5，确定性）签名，256B */
    public static byte[] sign(byte[] token) throws Exception {
        Signature s = Signature.getInstance("SHA1withRSA");
        s.initSign(key());
        s.update(token);
        return s.sign();
    }

    /** AUTH PUBLICKEY 载荷字节（base64 + " " + name + NUL） */
    public static byte[] publicKeyPayload(String name) throws Exception {
        return (publicKeyBase64() + " " + name + "\0").getBytes("UTF-8");
    }

    /** 524B RSAPublicKey 小端结构的 base64（诊断/与 adb pubkey 比对用）。
     *  公钥参数从内置证书取（与私钥同源同对）：Android 的私钥类（OpenSSLRSAPrivateKey）
     *  不暴露 publicExponent（在 CRT 子接口里），而公钥类实现 RSAPublicKey 完整可用。 */
    public static String publicKeyBase64() throws Exception {
        java.security.interfaces.RSAPublicKey pub =
                (java.security.interfaces.RSAPublicKey) certificate().getPublicKey();
        BigInteger n = pub.getModulus();
        BigInteger e = pub.getPublicExponent();
        int bits = n.bitLength();
        if (bits != 2048) {
            throw new IllegalStateException("内置 ADB 密钥必须 RSA-2048，实际 " + bits);
        }
        BigInteger r32 = BigInteger.ONE.shiftLeft(32);
        BigInteger n0inv = r32.subtract(n.mod(r32).modInverse(r32)).mod(r32);
        BigInteger rr = BigInteger.TWO.modPow(BigInteger.valueOf(2L * bits), n);
        ByteBuffer bb = ByteBuffer.allocate(4 + 4 + 256 + 256 + 4)
                .order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(64);           // modulus_size_words
        bb.putInt(n0inv.intValue());
        bb.put(le(n, 256));      // modulus（小端）
        bb.put(le(rr, 256));     // rr（小端）
        bb.putInt(e.intValue()); // exponent，结构体最后一个字段
        return Base64.getEncoder().encodeToString(bb.array());
    }

    /** BigInteger 大端补码 → 定长小端（高位补零） */
    private static byte[] le(BigInteger v, int len) {
        byte[] be = v.toByteArray();
        byte[] out = new byte[len];
        for (int i = 0; i < len && i < be.length; i++) {
            out[i] = be[be.length - 1 - i];
        }
        return out;
    }

    /** 内置自签证书（TLS 客户端认证用），与私钥同源，双端永不改动 */
    public static Certificate certificate() throws Exception {
        byte[] der = Base64.getDecoder().decode(CERT_B64);
        return CertificateFactory.getInstance("X.509")
                .generateCertificate(new java.io.ByteArrayInputStream(der));
    }

    /**
     * STLS 升级用 SSLContext：
     *   KeyManager = 内置私钥+证书（TLS 客户端认证）
     *   TrustManager = 信任一切（adbd 用临时自签证书，无法预知，不校验服务端）
     * 结果缓存（首次连接后复用）。
     */
    public static SSLContext tlsContext() throws Exception {
        SSLContext c = tlsCtx;
        if (c == null) {
            synchronized (AdbKeys.class) {
                if (tlsCtx == null) {
                    KeyStore ks = KeyStore.getInstance(KeyStore.getDefaultType());
                    ks.load(null, null);
                    ks.setKeyEntry("vsapp", key(), null,
                            new Certificate[]{certificate()});
                    KeyManagerFactory kmf = KeyManagerFactory.getInstance(
                            KeyManagerFactory.getDefaultAlgorithm());
                    kmf.init(ks, null);
                    TrustManager trustAll = new X509TrustManager() {
                        @Override
                        public void checkClientTrusted(X509Certificate[] chain, String authType) {
                        }

                        @Override
                        public void checkServerTrusted(X509Certificate[] chain, String authType) {
                        }

                        @Override
                        public X509Certificate[] getAcceptedIssuers() {
                            return new X509Certificate[0];
                        }
                    };
                    SSLContext ctx = SSLContext.getInstance("TLS");
                    ctx.init(kmf.getKeyManagers(), new TrustManager[]{trustAll}, null);
                    tlsCtx = ctx;
                }
                c = tlsCtx;
            }
        }
        return c;
    }
}
