# Protocol Notes

This document records the subset of the LocalSend protocol v2.2 implemented and verified in this repository. The receiver was tested with the LocalSend 1.17.0 desktop app on a PC and on a Kindle Oasis 1 running Android 4.4.2 (API 19).

## 1. Discovery

Default multicast endpoint:

- UDP group: `224.0.0.167`
- UDP port: `53317`

Announcement payload:

```json
{
  "alias": "Kindle Oasis 1",
  "version": "2.0",
  "deviceModel": "Kindle Oasis 1",
  "deviceType": "mobile",
  "fingerprint": "6E26ED204BAE28CAF54551C840F774AF7832B514DFBBC77957E374ADA7B62614",
  "port": 53317,
  "protocol": "https",
  "download": false,
  "announce": true
}
```

On startup the app joins the multicast group with `MulticastSocket` and a `WifiManager.MulticastLock`, and sends three announcements 700 ms apart. When it receives an announcement with `"announce": true` and a fingerprint different from its own, it replies with an HTTPS `POST /api/localsend/v2/register` request to the sender's IP and the `port` declared in the message. The request body uses the receiver's device info with `port` and `protocol` included and without `announce`.

The application does not implement automatic unicast discovery or multicast fallback; see section 6.

## 2. Fingerprint

When HTTPS is enabled, the LocalSend `fingerprint` is the SHA-256 hash of the DER-encoded self-signed X.509 certificate, formatted as uppercase hexadecimal with no separators.

The certificate bundled in this repository produces:

```text
6E26ED204BAE28CAF54551C840F774AF7832B514DFBBC77957E374ADA7B62614
```

## 3. HTTP API

All endpoints are served over HTTPS on port `53317`.

### `GET /api/localsend/v2/info`

Response `200 application/json`:

```json
{
  "alias": "Kindle Oasis 1",
  "version": "2.0",
  "deviceModel": "Kindle Oasis 1",
  "deviceType": "mobile",
  "fingerprint": "6E26ED204BAE28CAF54551C840F774AF7832B514DFBBC77957E374ADA7B62614",
  "download": false
}
```

The `version` value is `"2.0"` as used by the v2 endpoints, even though the protocol document is version 2.2. `download` is always `false` because the download API is not implemented.

### `POST /api/localsend/v2/register`

Used for discovery replies. The request body is ignored. The response body is the same device info JSON returned by `/info` (without `port` or `protocol`).

### `POST /api/localsend/v2/prepare-upload`

Request body:

```json
{
  "info": {
    "alias": "COPPER",
    "version": "2.0",
    "deviceModel": "Windows",
    "deviceType": "desktop",
    "fingerprint": "ignored",
    "port": 53317,
    "protocol": "https",
    "download": false
  },
  "files": {
    "f1": {
      "id": "f1",
      "fileName": "example.txt",
      "size": 42,
      "fileType": "text/plain",
      "sha256": "optional lowercase or uppercase hex"
    }
  }
}
```

The receiver uses each entry's `id`, `fileName`, `size`, and optional `sha256`. The `info.alias` value is shown in the confirmation dialog. Other fields are ignored.

Response `200 application/json`:

```json
{
  "sessionId": "32-hex-character-session-id",
  "files": {
    "f1": "32-hex-character-file-token"
  }
}
```

Behavior and errors:

- `400` when the JSON body is invalid or `files` is missing.
- `403 Rejected` when **Confirm before receive** is enabled and the user taps Reject, or when the confirmation timeout expires. The HTTP thread waits on a `CountDownLatch` for at most 5 seconds while the dialog is shown on the UI thread.
- Sessions and tokens are held in memory and are lost when the service stops or the process exits.

### `POST /api/localsend/v2/upload?sessionId=...&fileId=...&token=...`

Request body: raw file bytes, normally sent with `Content-Type: application/octet-stream`. The receiver reads exactly `Content-Length` bytes from the request stream.

Responses:

| Status | Meaning |
|---|---|
| `200` | File saved; empty body |
| `400` | Missing `sessionId`, `fileId`, or `token` |
| `403` | Invalid session or token |
| `422 Checksum mismatch` | Provided `sha256` does not match; the partial file is deleted |
| `500` | Directory or write failure |

Saved files are written to `/storage/emulated/0/Download/LocalSend/`. File names are sanitized by replacing `\ / : * ? " < > |` with `_`; existing names get a ` (1)`, ` (2)`, ... suffix.

### `POST /api/localsend/v2/cancel?sessionId=...`

Response `200` with an empty body. The session is removed if it exists.

### Unsupported endpoints

The reverse-transfer endpoints (`prepare-download`, `download`, `show`) are not implemented. Any other path returns `200 application/json` with `{"probe":"tls12-ok"}` for connectivity diagnostics.

## 4. TLS configuration

- Provider: Conscrypt 2.5.2 (`org.conscrypt:conscrypt-android:2.5.2`), registered via `Security.insertProviderAt(provider, 1)`.
- Server context: `SSLContext.getInstance("TLS", provider)` initialized with a custom `X509KeyManager` backed by the raw PKCS#8 RSA private key and X.509 certificate from assets.
- Socket factory: `SSLServerSocketFactory` from that context.
- NanoHTTPD: `makeSecure(factory, new String[]{"TLSv1.2"})`, which sets the `SSLServerSocket` enabled protocols to `TLSv1.2` only.
- Verified with `openssl s_client -tls1_2`: negotiated TLS 1.2 with `ECDHE-RSA-CHACHA20-POLY1305` and X25519. A TLS 1.3 attempt was rejected with alert 70 (protocol version).
- Outbound `POST /register` replies use Conscrypt as well, with a trust-all `X509TrustManager` and a permissive hostname verifier because peers use self-signed certificates.

## 5. Certificate generation

The bundled assets were generated with:

```bash
openssl req -x509 -newkey rsa:2048 -nodes -days 3650 \
  -subj "/CN=Kindle TLS Probe" \
  -addext "subjectAltName=IP:192.168.2.213,DNS:kindle.local" \
  -keyout key.pem -out cert.pem
openssl pkcs8 -topk8 -nocrypt -in key.pem -outform DER -out assets/device-key.p8
openssl x509 -in cert.pem -outform DER -out assets/device-cert.der
openssl x509 -in cert.pem -outform DER | openssl dgst -sha256 -hex
```

The SHA-256 output (uppercase, without colons) is the LocalSend `fingerprint`. The `subjectAltName` IP is deployment-specific; LocalSend identifies peers by certificate fingerprint rather than hostname, but regenerate the certificate if the device IP or identity changes.

## 6. Multicast issue and unicast trigger

In the test environment the PC (LocalSend 1.17.0) only received multicast announcements from a NAS on its ZeroTier interface and did not receive the Kindle's announcements on the Ethernet interface. The Kindle and PC were on the same `192.168.2.0/24` network and could reach each other by unicast.

Workaround that was verified: send a single unicast UDP announcement from the PC to the device on port `53317`:

```json
{
  "alias": "COPPER-PC",
  "version": "2.0",
  "deviceModel": "Windows",
  "deviceType": "desktop",
  "fingerprint": "a-different-fingerprint-from-the-device",
  "port": 53317,
  "protocol": "https",
  "download": false,
  "announce": true
}
```

A minimal Python sender:

```python
import json
import socket

message = json.dumps({
    "alias": "PC", "version": "2.0", "deviceModel": "Windows",
    "deviceType": "desktop", "fingerprint": "pc-trigger",
    "port": 53317, "protocol": "https", "download": False,
    "announce": True,
}, separators=(",", ":")).encode()

sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
sock.sendto(message, ("192.168.2.213", 53317))
sock.close()
```

The device receives the announcement, sees a different fingerprint, and sends `POST /api/localsend/v2/register` to `https://<PC-IP>:53317`. The PC's LocalSend then lists the device without relying on multicast. Entering the device IP manually is an alternative.

## 7. NanoHTTPD status-line pitfall

NanoHTTPD 2.3.1 builds the response status line from `IStatus.getDescription()`. A custom `IStatus` must include the numeric code in its description, for example:

```java
public int getRequestStatus() { return 422; }
public String getDescription() { return "422 Checksum mismatch"; }
```

Returning only `"Checksum mismatch"` produces a malformed status line (`HTTP/1.1 Checksum mismatch`) that clients reject.

## 8. Regression coverage

`tests/protocol_test.py` covers: `GET /info`, `POST /register`, `POST /prepare-upload`, a successful upload, byte-for-byte verification via `adb pull`, `403` for an invalid token, `422` for a checksum mismatch (and removal of the rejected file), and `cancel`.
