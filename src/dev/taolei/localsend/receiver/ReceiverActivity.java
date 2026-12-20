package dev.taolei.localsend.receiver;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.SharedPreferences;
import android.net.wifi.WifiManager;
import android.os.Bundle;
import android.os.Environment;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.CompoundButton;
import android.widget.ListView;
import android.widget.Switch;
import android.widget.TextView;

import org.conscrypt.Conscrypt;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.HttpURLConnection;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.MulticastSocket;
import java.net.NetworkInterface;
import java.net.Socket;
import java.net.URL;
import java.net.URLConnection;
import java.net.URLDecoder;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.Principal;
import java.security.PrivateKey;
import java.security.Provider;
import java.security.Security;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.net.ssl.HostnameVerifier;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.KeyManager;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLServerSocketFactory;
import javax.net.ssl.SSLSession;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509KeyManager;
import javax.net.ssl.X509TrustManager;

import fi.iki.elonen.NanoHTTPD;
import fi.iki.elonen.NanoHTTPD.IHTTPSession;
import fi.iki.elonen.NanoHTTPD.Response;

public class ReceiverActivity extends Activity {

    private static final String TAG = "LocalSendReceiver";
    private static final int PORT = 53317;
    private static final String MULTICAST_ADDR = "224.0.0.167";
    private static final String ALIAS = "Kindle Oasis 1";
    private static final String DEVICE_MODEL = "Kindle Oasis 1";
    private static final String DEVICE_TYPE = "mobile";
    private static final String PROTOCOL_VERSION = "2.0";
    private static final String PREFS_NAME = "settings";
    private static final String PREF_CONFIRM = "confirm_before_receive";
    private static final long CONFIRM_TIMEOUT_SECONDS = 5L;

    private TextView statusText;
    private TextView endpointText;
    private Button toggleButton;
    private Switch confirmSwitch;
    private ListView fileList;
    private FileListAdapter fileAdapter;
    private final List<FileEntry> fileEntries = new ArrayList<FileEntry>();

    private NanoHTTPD server;
    private MulticastSocket udpSocket;
    private WifiManager.MulticastLock multicastLock;
    private Provider provider;
    private String fingerprint;
    private volatile boolean running = false;
    private final Map<String, UploadSession> sessions = new ConcurrentHashMap<String, UploadSession>();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        statusText = (TextView) findViewById(R.id.status_text);
        endpointText = (TextView) findViewById(R.id.endpoint_text);
        toggleButton = (Button) findViewById(R.id.toggle_button);
        confirmSwitch = (Switch) findViewById(R.id.confirm_switch);
        fileList = (ListView) findViewById(R.id.file_list);

        fileAdapter = new FileListAdapter();
        fileList.setAdapter(fileAdapter);

        SharedPreferences prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        confirmSwitch.setChecked(prefs.getBoolean(PREF_CONFIRM, false));
        confirmSwitch.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
                        .edit().putBoolean(PREF_CONFIRM, isChecked).apply();
                log("CONFIRM_BEFORE_RECEIVE=" + isChecked);
            }
        });

        toggleButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (running) {
                    stopReceiver();
                } else {
                    startReceiver();
                }
            }
        });

        updateEndpointText();
        refreshFileList();
        startReceiver();
    }

    @Override
    protected void onDestroy() {
        shutdownReceiver();
        super.onDestroy();
    }

    private void log(String line) {
        Log.i(TAG, line);
    }

    private void updateEndpointText() {
        if (endpointText != null) {
            endpointText.setText(getString(R.string.endpoint_format, findLocalIp(), PORT));
        }
    }

    private void updateUiState(final boolean isRunning) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (statusText != null) {
                    statusText.setText(isRunning ? R.string.status_running : R.string.status_stopped);
                }
                if (toggleButton != null) {
                    toggleButton.setText(isRunning ? R.string.action_stop : R.string.action_start);
                }
            }
        });
    }

    private synchronized void startReceiver() {
        if (running) return;
        running = true;
        updateEndpointText();
        updateUiState(true);
        new Thread(new Runnable() {
            @Override
            public void run() {
                startServer();
            }
        }, "receiver-start").start();
    }

    private synchronized void stopReceiver() {
        if (!running && server == null && udpSocket == null) return;
        running = false;
        sessions.clear();
        shutdownReceiver();
        updateUiState(false);
    }

    private void shutdownReceiver() {
        running = false;
        if (udpSocket != null) {
            try { udpSocket.close(); } catch (Throwable ignored) {}
            udpSocket = null;
        }
        if (multicastLock != null) {
            try { multicastLock.release(); } catch (Throwable ignored) {}
            multicastLock = null;
        }
        if (server != null) {
            try { server.stop(); } catch (Throwable ignored) {}
            server = null;
        }
        sessions.clear();
    }

    private void startServer() {
        try {
            log("SDK=" + android.os.Build.VERSION.SDK_INT + " ABI=" + android.os.Build.CPU_ABI);
            if (provider == null) {
                provider = Conscrypt.newProvider();
                Security.insertProviderAt(provider, 1);
            }
            log("provider=" + provider.getName() + " version=" + provider.getVersion());

            PrivateKey privateKey = loadPrivateKey();
            byte[] certBytes = loadCertificateBytes();
            X509Certificate certificate = parseCertificate(certBytes);
            if (fingerprint == null) {
                fingerprint = hex(MessageDigest.getInstance("SHA-256").digest(certBytes));
            }
            log("key=" + privateKey.getAlgorithm() + " cert=" + certificate.getSubjectDN()
                    + " fingerprint=" + fingerprint);

            SSLContext context = SSLContext.getInstance("TLS", provider);
            context.init(new KeyManager[]{new RawKeyManager(privateKey, certificate)}, null, null);
            final SSLServerSocketFactory factory = context.getServerSocketFactory();

            SSLServerSocket probe = (SSLServerSocket) factory.createServerSocket(0);
            log("supported protocols=" + join(probe.getSupportedProtocols()));
            probe.close();

            final NanoHTTPD[] holder = new NanoHTTPD[1];
            NanoHTTPD httpServer = new NanoHTTPD("0.0.0.0", PORT) {
                @Override
                public Response serve(IHTTPSession session) {
                    String uri = session.getUri();
                    String path = uri == null ? "" : uri.split("\\?")[0];
                    log("HTTP " + session.getMethod() + " " + uri);
                    if ("/api/localsend/v2/register".equals(path)
                            || "/api/localsend/v2/info".equals(path)) {
                        return jsonResponse(deviceInfoJson(false, false));
                    }
                    if ("/api/localsend/v2/prepare-upload".equals(path)) {
                        return handlePrepareUpload(session);
                    }
                    if ("/api/localsend/v2/upload".equals(path)) {
                        return handleUpload(session);
                    }
                    if ("/api/localsend/v2/cancel".equals(path)) {
                        return handleCancel(session);
                    }
                    return jsonResponse("{\"probe\":\"tls12-ok\"}");
                }
            };
            httpServer.makeSecure(factory, new String[]{"TLSv1.2"});
            holder[0] = httpServer;
            if (!running) {
                httpServer.stop();
                return;
            }
            server = httpServer;
            httpServer.start();
            log("LISTENING https://0.0.0.0:" + PORT + " (TLSv1.2 only)");

            startDiscovery();
            updateUiState(true);
        } catch (Throwable t) {
            log("FATAL: " + t);
            Log.e(TAG, "startup failed", t);
            running = false;
            updateUiState(false);
        }
    }

    private void startDiscovery() {
        try {
            WifiManager wifi = (WifiManager) getSystemService(Context.WIFI_SERVICE);
            if (wifi != null) {
                multicastLock = wifi.createMulticastLock("localsend-receiver");
                multicastLock.setReferenceCounted(false);
                multicastLock.acquire();
                log("multicast lock acquired");
            }
            udpSocket = new MulticastSocket(null);
            udpSocket.setReuseAddress(true);
            udpSocket.bind(new InetSocketAddress(PORT));
            udpSocket.joinGroup(InetAddress.getByName(MULTICAST_ADDR));
            log("UDP joined " + MULTICAST_ADDR + ":" + PORT);

            new Thread(new Runnable() {
                @Override
                public void run() {
                    receiveLoop();
                }
            }, "ls-udp-recv").start();

            for (int i = 0; i < 3 && running; i++) {
                sendAnnounce();
                Thread.sleep(700);
            }
        } catch (Throwable t) {
            log("DISCOVERY-FATAL: " + t);
            Log.e(TAG, "discovery failed", t);
        }
    }

    private void receiveLoop() {
        MulticastSocket socket = udpSocket;
        while (running && socket != null) {
            try {
                byte[] buffer = new byte[4096];
                DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
                socket.receive(packet);
                String message = new String(packet.getData(), packet.getOffset(),
                        packet.getLength(), "UTF-8");
                log("UDP <- " + packet.getAddress().getHostAddress() + ":" + packet.getPort()
                        + " " + message);
                if (!Pattern.compile("\"announce\"\\s*:\\s*true").matcher(message).find()) {
                    continue;
                }
                String remoteFingerprint = extractString(message, "fingerprint");
                if (remoteFingerprint != null && remoteFingerprint.equalsIgnoreCase(fingerprint)) {
                    log("self announce ignored");
                    continue;
                }
                int remotePort = PORT;
                Matcher portMatcher = Pattern.compile("\"port\"\\s*:\\s*(\\d+)").matcher(message);
                if (portMatcher.find()) remotePort = Integer.parseInt(portMatcher.group(1));
                String remoteProtocol = extractString(message, "protocol");
                if (remoteProtocol == null || remoteProtocol.length() == 0) remoteProtocol = "https";
                replyRegister(packet.getAddress().getHostAddress(), remotePort, remoteProtocol);
            } catch (Throwable t) {
                if (running) log("UDP-ERR: " + t);
            }
        }
    }

    private void sendAnnounce() {
        try {
            byte[] data = deviceInfoJson(true, true).getBytes("UTF-8");
            DatagramPacket packet = new DatagramPacket(data, data.length,
                    InetAddress.getByName(MULTICAST_ADDR), PORT);
            udpSocket.send(packet);
            log("UDP -> announce " + new String(data, "UTF-8"));
        } catch (Throwable t) {
            log("UDP-SEND-FAIL: " + t);
        }
    }

    private void replyRegister(String ip, int port, String protocol) {
        final String url = protocol + "://" + ip + ":" + port + "/api/localsend/v2/register";
        try {
            URLConnection connection = new URL(url).openConnection();
            connection.setConnectTimeout(3000);
            connection.setReadTimeout(3000);
            if (connection instanceof HttpsURLConnection) {
                HttpsURLConnection https = (HttpsURLConnection) connection;
                https.setHostnameVerifier(new HostnameVerifier() {
                    public boolean verify(String hostname, SSLSession session) {
                        return true;
                    }
                });
                SSLContext clientContext = SSLContext.getInstance("TLS", provider);
                clientContext.init(null, new TrustManager[]{new TrustAllManager()}, null);
                https.setSSLSocketFactory(clientContext.getSocketFactory());
            }
            connection.setDoOutput(true);
            connection.setRequestProperty("Content-Type", "application/json");
            if (connection instanceof HttpURLConnection) {
                ((HttpURLConnection) connection).setRequestMethod("POST");
            }
            OutputStream out = connection.getOutputStream();
            out.write(deviceInfoJson(true, false).getBytes("UTF-8"));
            out.close();
            int code = (connection instanceof HttpURLConnection)
                    ? ((HttpURLConnection) connection).getResponseCode() : 200;
            log("REGISTER -> " + url + " code=" + code);
        } catch (Throwable t) {
            log("REGISTER-FAIL " + url + " : " + t);
        }
    }

    private String deviceInfoJson(boolean withPort, boolean announce) {
        StringBuilder sb = new StringBuilder("{");
        sb.append("\"alias\":\"").append(ALIAS).append("\",");
        sb.append("\"version\":\"").append(PROTOCOL_VERSION).append("\",");
        sb.append("\"deviceModel\":\"").append(DEVICE_MODEL).append("\",");
        sb.append("\"deviceType\":\"").append(DEVICE_TYPE).append("\",");
        sb.append("\"fingerprint\":\"").append(fingerprint).append("\",");
        if (withPort) {
            sb.append("\"port\":").append(PORT).append(",");
            sb.append("\"protocol\":\"https\",");
        }
        sb.append("\"download\":false");
        if (announce) sb.append(",\"announce\":true");
        sb.append("}");
        return sb.toString();
    }

    private Response handlePrepareUpload(IHTTPSession session) {
        try {
            byte[] body = readBody(session);
            String bodyText = new String(body, "UTF-8");
            JSONObject root = new JSONObject(bodyText);
            JSONObject files = root.getJSONObject("files");

            if (isConfirmBeforeReceive()) {
                if (!confirmReceive(root, files)) {
                    log("PREPARE rejected by user");
                    return statusResponse(new CustomStatus(403, "Rejected"), "");
                }
            }

            UploadSession upload = new UploadSession();
            upload.id = UUID.randomUUID().toString().replace("-", "");
            JSONObject tokens = new JSONObject();
            Iterator<String> keys = files.keys();
            while (keys.hasNext()) {
                String key = keys.next();
                JSONObject file = files.getJSONObject(key);
                FileMeta meta = new FileMeta();
                meta.id = file.optString("id", key);
                meta.fileName = file.optString("fileName", meta.id);
                meta.size = file.optLong("size", 0L);
                meta.sha256 = file.optString("sha256", "");
                meta.token = UUID.randomUUID().toString().replace("-", "");
                upload.files.put(meta.id, meta);
                tokens.put(meta.id, meta.token);
                log("PREPARE file id=" + meta.id + " name=" + meta.fileName
                        + " size=" + meta.size + " sha=" + meta.sha256);
            }
            sessions.put(upload.id, upload);
            JSONObject result = new JSONObject();
            result.put("sessionId", upload.id);
            result.put("files", tokens);
            log("PREPARE session=" + upload.id + " files=" + upload.files.size());
            return jsonResponse(result.toString());
        } catch (Throwable t) {
            log("PREPARE-ERR: " + t);
            return statusResponse(Response.Status.BAD_REQUEST, "invalid body");
        }
    }

    private Response handleUpload(IHTTPSession session) {
        Map<String, String> query = parseQuery(session.getQueryParameterString());
        String sessionId = query.get("sessionId");
        String fileId = query.get("fileId");
        String token = query.get("token");
        if (sessionId == null || fileId == null || token == null) {
            return statusResponse(Response.Status.BAD_REQUEST, "missing parameters");
        }
        UploadSession upload = sessions.get(sessionId);
        if (upload == null) {
            return statusResponse(Response.Status.FORBIDDEN, "invalid session");
        }
        FileMeta meta = upload.files.get(fileId);
        if (meta == null || !token.equals(meta.token)) {
            return statusResponse(Response.Status.FORBIDDEN, "invalid token");
        }
        File downloadDir = Environment.getExternalStoragePublicDirectory(
                Environment.DIRECTORY_DOWNLOADS);
        File targetDir = new File(downloadDir, "LocalSend");
        if (!targetDir.exists() && !targetDir.mkdirs()) {
            return statusResponse(Response.Status.INTERNAL_ERROR, "cannot create directory");
        }
        String name = sanitizeFileName(meta.fileName);
        if (name.length() == 0) name = fileId;
        File output = new File(targetDir, name);
        int suffix = 1;
        while (output.exists()) {
            output = new File(targetDir, name + " (" + suffix + ")");
            suffix++;
        }
        try {
            int length = contentLength(session);
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            FileOutputStream out = new FileOutputStream(output);
            InputStream in = session.getInputStream();
            byte[] buffer = new byte[8192];
            int remaining = length;
            int count;
            while (remaining > 0
                    && (count = in.read(buffer, 0, Math.min(buffer.length, remaining))) != -1) {
                out.write(buffer, 0, count);
                digest.update(buffer, 0, count);
                remaining -= count;
            }
            out.close();
            String actualSha = hex(digest.digest());
            if (meta.sha256 != null && meta.sha256.length() > 0
                    && !actualSha.equalsIgnoreCase(meta.sha256)) {
                output.delete();
                log("UPLOAD checksum mismatch expected=" + meta.sha256 + " actual=" + actualSha);
                return statusResponse(new CustomStatus(422, "Checksum mismatch"), "");
            }
            log("UPLOAD saved " + output.getAbsolutePath() + " bytes=" + length
                    + " sha=" + actualSha);
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    refreshFileList();
                }
            });
            return statusResponse(Response.Status.OK, "");
        } catch (Throwable t) {
            log("UPLOAD-ERR: " + t);
            return statusResponse(Response.Status.INTERNAL_ERROR, "upload failed");
        }
    }

    private boolean isConfirmBeforeReceive() {
        return getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
                .getBoolean(PREF_CONFIRM, false);
    }

    private boolean confirmReceive(JSONObject root, JSONObject files) {
        if (isFinishing()) return false;
        JSONObject info = root.optJSONObject("info");
        String alias = info == null ? "Unknown" : info.optString("alias", "Unknown");
        StringBuilder summary = new StringBuilder();
        long total = 0L;
        Iterator<String> keys = files.keys();
        while (keys.hasNext()) {
            JSONObject file = files.optJSONObject(keys.next());
            if (file == null) continue;
            String name = file.optString("fileName", file.optString("id", "?"));
            long size = file.optLong("size", 0L);
            total += size;
            if (summary.length() > 0) summary.append("\n");
            summary.append(name).append(" (").append(formatSize(size)).append(")");
        }
        if (summary.length() == 0) summary.append("(no files)");
        final String message = getString(R.string.dialog_message_format, alias)
                + "\n\n" + summary.toString() + "\n\n"
                + getString(R.string.dialog_total_format, formatSize(total));

        final CountDownLatch latch = new CountDownLatch(1);
        final AtomicBoolean accepted = new AtomicBoolean(false);
        final AlertDialog[] dialogHolder = new AlertDialog[1];

        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (isFinishing()) {
                    latch.countDown();
                    return;
                }
                AlertDialog.Builder builder = new AlertDialog.Builder(ReceiverActivity.this);
                builder.setTitle(R.string.dialog_title);
                builder.setMessage(message);
                builder.setPositiveButton(R.string.dialog_accept,
                        new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface dialog, int which) {
                                accepted.set(true);
                                latch.countDown();
                            }
                        });
                builder.setNegativeButton(R.string.dialog_reject,
                        new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface dialog, int which) {
                                accepted.set(false);
                                latch.countDown();
                            }
                        });
                builder.setOnCancelListener(new DialogInterface.OnCancelListener() {
                    @Override
                    public void onCancel(DialogInterface dialog) {
                        accepted.set(false);
                        latch.countDown();
                    }
                });
                AlertDialog dialog = builder.create();
                dialogHolder[0] = dialog;
                dialog.show();
            }
        });

        try {
            boolean answered = latch.await(CONFIRM_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            if (!answered) {
                log("CONFIRM timeout");
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (dialogHolder[0] != null && dialogHolder[0].isShowing()) {
                            dialogHolder[0].dismiss();
                        }
                    }
                });
                return false;
            }
            return accepted.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private Response handleCancel(IHTTPSession session) {
        Map<String, String> query = parseQuery(session.getQueryParameterString());
        String sessionId = query.get("sessionId");
        if (sessionId != null) {
            UploadSession removed = sessions.remove(sessionId);
            log("CANCEL session=" + sessionId + " existed=" + (removed != null));
        }
        return statusResponse(Response.Status.OK, "");
    }

    private void refreshFileList() {
        if (fileList == null || fileAdapter == null) return;
        File targetDir = new File(Environment.getExternalStoragePublicDirectory(
                Environment.DIRECTORY_DOWNLOADS), "LocalSend");
        List<FileEntry> entries = new ArrayList<FileEntry>();
        File[] files = targetDir.listFiles();
        if (files != null) {
            for (File file : files) {
                if (file.isFile()) {
                    entries.add(new FileEntry(file.getName(), file.length(), file.lastModified()));
                }
            }
        }
        Collections.sort(entries, new Comparator<FileEntry>() {
            @Override
            public int compare(FileEntry a, FileEntry b) {
                if (a.lastModified == b.lastModified) return a.name.compareToIgnoreCase(b.name);
                return a.lastModified > b.lastModified ? -1 : 1;
            }
        });
        fileEntries.clear();
        fileEntries.addAll(entries);
        fileAdapter.notifyDataSetChanged();
    }

    private static String formatSize(long bytes) {
        if (bytes < 1024L) return bytes + " B";
        double value = bytes;
        String[] units = {"KB", "MB", "GB"};
        int index = -1;
        while (value >= 1024.0 && index < units.length - 1) {
            value /= 1024.0;
            index++;
        }
        return String.format(Locale.US, "%.1f %s", value, units[index]);
    }

    private static String findLocalIp() {
        try {
            Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
            while (interfaces != null && interfaces.hasMoreElements()) {
                NetworkInterface networkInterface = interfaces.nextElement();
                if (networkInterface.isLoopback() || !networkInterface.isUp()) continue;
                Enumeration<InetAddress> addresses = networkInterface.getInetAddresses();
                while (addresses.hasMoreElements()) {
                    InetAddress address = addresses.nextElement();
                    if (address instanceof Inet4Address
                            && !address.isLoopbackAddress()
                            && address.isSiteLocalAddress()) {
                        return address.getHostAddress();
                    }
                }
            }
        } catch (Throwable t) {
            logStatic("IP-ERR: " + t);
        }
        return "0.0.0.0";
    }

    private class FileListAdapter extends BaseAdapter {
        @Override
        public int getCount() {
            return fileEntries.size();
        }

        @Override
        public Object getItem(int position) {
            return fileEntries.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            View row = convertView;
            if (row == null) {
                row = LayoutInflater.from(ReceiverActivity.this)
                        .inflate(R.layout.item_file, parent, false);
            }
            TextView nameView = (TextView) row.findViewById(R.id.file_name);
            TextView sizeView = (TextView) row.findViewById(R.id.file_size);
            FileEntry entry = fileEntries.get(position);
            nameView.setText(entry.name);
            sizeView.setText(formatSize(entry.size));
            return row;
        }
    }

    private static class FileEntry {
        final String name;
        final long size;
        final long lastModified;

        FileEntry(String name, long size, long lastModified) {
            this.name = name;
            this.size = size;
            this.lastModified = lastModified;
        }
    }

    private static byte[] readBody(IHTTPSession session) throws Exception {
        int length = contentLength(session);
        byte[] data = new byte[length];
        InputStream in = session.getInputStream();
        int offset = 0;
        while (offset < length) {
            int count = in.read(data, offset, length - offset);
            if (count < 0) break;
            offset += count;
        }
        if (offset == length) return data;
        byte[] trimmed = new byte[offset];
        System.arraycopy(data, 0, trimmed, 0, offset);
        return trimmed;
    }

    private static int contentLength(IHTTPSession session) {
        String value = session.getHeaders().get("content-length");
        if (value == null) return 0;
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static Map<String, String> parseQuery(String query) {
        Map<String, String> result = new HashMap<String, String>();
        if (query == null) return result;
        try {
            for (String part : query.split("&")) {
                int index = part.indexOf('=');
                if (index < 0) continue;
                String key = URLDecoder.decode(part.substring(0, index), "UTF-8");
                String value = URLDecoder.decode(part.substring(index + 1), "UTF-8");
                result.put(key, value);
            }
        } catch (Exception e) {
            logStatic("QUERY-ERR: " + e);
        }
        return result;
    }

    private static void logStatic(String line) {
        Log.i(TAG, line);
    }

    private static String sanitizeFileName(String name) {
        if (name == null) return "";
        return name.replaceAll("[\\\\/:*?\"<>|]", "_").trim();
    }

    private static Response jsonResponse(String json) {
        return NanoHTTPD.newFixedLengthResponse(Response.Status.OK, "application/json", json);
    }

    private static Response statusResponse(Response.IStatus status, String text) {
        return NanoHTTPD.newFixedLengthResponse(status, "text/plain", text);
    }

    private static String extractString(String json, String key) {
        Matcher matcher = Pattern.compile("\"" + key + "\"\\s*:\\s*\"([^\"]+)\"").matcher(json);
        return matcher.find() ? matcher.group(1) : null;
    }

    private static String hex(byte[] bytes) {
        char[] digits = "0123456789ABCDEF".toCharArray();
        char[] result = new char[bytes.length * 2];
        for (int i = 0; i < bytes.length; i++) {
            int value = bytes[i] & 0xFF;
            result[i * 2] = digits[value >>> 4];
            result[i * 2 + 1] = digits[value & 0x0F];
        }
        return new String(result);
    }

    private static String join(String[] values) {
        if (values == null) return "(null)";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < values.length; i++) {
            if (i > 0) sb.append(", ");
            sb.append(values[i]);
        }
        return sb.toString();
    }

    private PrivateKey loadPrivateKey() throws Exception {
        InputStream in = getAssets().open("device-key.p8");
        byte[] bytes = readAll(in);
        return KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(bytes));
    }

    private byte[] loadCertificateBytes() throws Exception {
        InputStream in = getAssets().open("device-cert.der");
        return readAll(in);
    }

    private X509Certificate parseCertificate(byte[] bytes) throws Exception {
        return (X509Certificate) CertificateFactory.getInstance("X.509")
                .generateCertificate(new ByteArrayInputStream(bytes));
    }

    private static byte[] readAll(InputStream in) throws Exception {
        try {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            int count;
            while ((count = in.read(buffer)) != -1) out.write(buffer, 0, count);
            return out.toByteArray();
        } finally {
            in.close();
        }
    }

    private static class RawKeyManager implements X509KeyManager {
        private static final String ALIAS = "receiver";
        private final PrivateKey key;
        private final X509Certificate cert;

        RawKeyManager(PrivateKey key, X509Certificate cert) {
            this.key = key;
            this.cert = cert;
        }

        public String[] getClientAliases(String keyType, Principal[] issuers) { return null; }
        public String chooseClientAlias(String[] keyType, Principal[] issuers, Socket socket) { return null; }
        public String[] getServerAliases(String keyType, Principal[] issuers) { return new String[]{ALIAS}; }
        public String chooseServerAlias(String keyType, Principal[] issuers, Socket socket) { return ALIAS; }
        public X509Certificate[] getCertificateChain(String alias) { return new X509Certificate[]{cert}; }
        public PrivateKey getPrivateKey(String alias) { return key; }
    }

    private static class UploadSession {
        String id;
        final Map<String, FileMeta> files = new ConcurrentHashMap<String, FileMeta>();
    }

    private static class FileMeta {
        String id;
        String fileName;
        long size;
        String sha256;
        String token;
    }

    private static class CustomStatus implements Response.IStatus {
        private final int code;
        private final String description;

        CustomStatus(int code, String description) {
            this.code = code;
            this.description = description;
        }

        public int getRequestStatus() {
            return code;
        }

        public String getDescription() {
            return code + " " + description;
        }
    }

    private static class TrustAllManager implements X509TrustManager {
        public void checkClientTrusted(X509Certificate[] chain, String authType) {}
        public void checkServerTrusted(X509Certificate[] chain, String authType) {}
        public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
    }
}
