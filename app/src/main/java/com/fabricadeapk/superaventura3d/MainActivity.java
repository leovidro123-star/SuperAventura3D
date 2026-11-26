package com.fabricadeapk.superaventura3d;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import android.text.InputType;
import android.view.View;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.EditText;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.URLDecoder;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

public class MainActivity extends Activity {

    private static final int IMPORT_REQ = 3001;
    private static final String HOST = "app.local";

    private WebView webView;
    private File charsRoot;
    private String pendingRole = "playable";
    private String pendingTargetChar = "";

    @SuppressLint({"SetJavaScriptEnabled", "AddJavascriptInterface"})
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        enterFullscreen();

        charsRoot = new File(getFilesDir(), "chars");
        new File(charsRoot, "playable").mkdirs();
        new File(charsRoot, "boss").mkdirs();
        new File(charsRoot, "npc").mkdirs();

        webView = new WebView(this);
        setContentView(webView);

        WebSettings ws = webView.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        ws.setAllowFileAccess(true);
        ws.setMediaPlaybackRequiresUserGesture(false);
        webView.setLayerType(View.LAYER_TYPE_HARDWARE, null);

        webView.addJavascriptInterface(new GameBridge(), "AndroidGame");
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest req) {
                Uri u = req.getUrl();
                if (HOST.equals(u.getHost())) return serveRequest(u);
                return super.shouldInterceptRequest(view, req);
            }
        });

        webView.loadUrl("https://" + HOST + "/index.html");
    }

    private WebResourceResponse serveRequest(Uri uri) {
        Map<String, String> headers = new HashMap<>();
        headers.put("Access-Control-Allow-Origin", "*");
        try {
            String path = uri.getPath();
            if (path == null || path.equals("/")) path = "/index.html";
            if (path.startsWith("/chars/")) {
                String rel = URLDecoder.decode(path.substring("/chars/".length()), "UTF-8");
                File target = new File(charsRoot, rel);
                if (!target.getCanonicalPath().startsWith(charsRoot.getCanonicalPath())) {
                    return new WebResourceResponse("text/plain", "UTF-8", 403, "Forbidden", headers, null);
                }
                if (target.exists() && target.isFile()) {
                    return new WebResourceResponse(guessMime(rel), null, 200, "OK", headers, new FileInputStream(target));
                }
            } else {
                String rel = URLDecoder.decode(path.replaceFirst("^/+", ""), "UTF-8");
                InputStream is = getAssets().open("www/" + rel);
                return new WebResourceResponse(guessMime(rel), "UTF-8", 200, "OK", headers, is);
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
        return new WebResourceResponse("text/plain", "UTF-8", 404, "Not Found", headers, null);
    }

    private String guessMime(String p) {
        String l = p.toLowerCase(Locale.ROOT);
        if (l.endsWith(".html")) return "text/html";
        if (l.endsWith(".js")) return "application/javascript";
        if (l.endsWith(".css")) return "text/css";
        if (l.endsWith(".json")) return "application/json";
        if (l.endsWith(".glb")) return "model/gltf-binary";
        if (l.endsWith(".gltf")) return "model/gltf+json";
        return "application/octet-stream";
    }

    private void openDownloadPicker(String role, String targetChar) {
        pendingRole = role;
        pendingTargetChar = targetChar != null ? targetChar : "";
        try {
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.setType("*/*");
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                Uri dlUri = Uri.parse("content://com.android.externalstorage.documents/document/primary%3ADownload");
                intent.putExtra(DocumentsContract.EXTRA_INITIAL_URI, dlUri);
            }
            startActivityForResult(Intent.createChooser(intent, "Escolher Personagem na Pasta Download"), IMPORT_REQ);
        } catch (Exception e) {
            Intent fallback = new Intent(Intent.ACTION_GET_CONTENT);
            fallback.addCategory(Intent.CATEGORY_OPENABLE);
            fallback.setType("*/*");
            startActivityForResult(Intent.createChooser(fallback, "Escolher Arquivo 3D"), IMPORT_REQ);
        }
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == IMPORT_REQ && res == RESULT_OK && data != null && data.getData() != null) {
            processImportedUri(data.getData());
        }
    }

    private void processImportedUri(Uri uri) {
        new Thread(() -> {
            try (InputStream in = getContentResolver().openInputStream(uri)) {
                if (in == null) return;
                ByteArrayOutputStream baos = new ByteArrayOutputStream();
                byte[] buf = new byte[16384];
                int r;
                while ((r = in.read(buf)) != -1) baos.write(buf, 0, r);
                byte[] bytes = baos.toByteArray();
                String fileName = getFileName(uri);
                runOnUiThread(() -> handleImportedBytes(bytes, fileName));
            } catch (Exception e) {
                e.printStackTrace();
                runOnUiThread(() -> Toast.makeText(this, "Erro ao ler arquivo da pasta Download", Toast.LENGTH_LONG).show());
            }
        }).start();
    }

    private void handleImportedBytes(byte[] bytes, String fileName) {
        if ("playable_anim".equals(pendingRole) && !pendingTargetChar.isEmpty()) {
            String cleanAnim = sanitize(fileName.replaceAll("(?i)\\.(fbx|glb|zip)$", ""));
            if (cleanAnim.isEmpty()) cleanAnim = "mov_" + System.currentTimeMillis();
            File animDir = new File(new File(new File(charsRoot, "playable"), pendingTargetChar), "animations");
            animDir.mkdirs();
            writeBytes(new File(animDir, cleanAnim + ".fbx"), bytes);
            Toast.makeText(this, "Movimento '" + cleanAnim + "' adicionado!", Toast.LENGTH_SHORT).show();
            notifyJs("playable", pendingTargetChar);
            return;
        }

        boolean isZip = fileName.toLowerCase(Locale.ROOT).endsWith(".zip") ||
                (bytes.length >= 4 && bytes[0] == 0x50 && bytes[1] == 0x4B && bytes[2] == 0x03 && bytes[3] == 0x04);

        if (isZip) {
            importZipCharacter(bytes, fileName, pendingRole);
            return;
        }

        String lower = fileName.toLowerCase(Locale.ROOT);
        String ext = (lower.endsWith(".glb") || lower.endsWith(".gltf")) ? ".glb" : ".fbx";
        String cleanName = sanitize(fileName.replaceAll("(?i)\\.(fbx|glb|gltf)$", ""));
        promptAndSaveSingle(bytes, cleanName, ext, pendingRole);
    }

    private void importZipCharacter(byte[] zipBytes, String zipName, String role) {
        new Thread(() -> {
            Map<String, byte[]> models = new LinkedHashMap<>();
            try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(zipBytes))) {
                ZipEntry e;
                while ((e = zis.getNextEntry()) != null) {
                    if (e.isDirectory()) continue;
                    String bn = new File(e.getName()).getName();
                    if (e.getName().startsWith("__MACOSX/") || bn.startsWith("._")) continue;
                    String l = bn.toLowerCase(Locale.ROOT);
                    if (l.endsWith(".fbx") || l.endsWith(".glb") || l.endsWith(".gltf")) {
                        ByteArrayOutputStream baos = new ByteArrayOutputStream();
                        byte[] buf = new byte[16384];
                        int r;
                        while ((r = zis.read(buf)) != -1) baos.write(buf, 0, r);
                        models.put(bn, baos.toByteArray());
                    }
                }
            } catch (Exception ex) { ex.printStackTrace(); }

            runOnUiThread(() -> {
                if (models.isEmpty()) {
                    Toast.makeText(this, "Nenhum .FBX ou .GLB encontrado dentro do ZIP.", Toast.LENGTH_LONG).show();
                    return;
                }
                String defName = sanitize(zipName.replaceAll("(?i)\\.zip$", ""));
                EditText input = new EditText(this);
                input.setInputType(InputType.TYPE_CLASS_TEXT);
                input.setText(defName.isEmpty() ? "Personagem" : defName);
                new AlertDialog.Builder(this)
                        .setTitle("Salvar do ZIP (" + models.size() + " arq.)")
                        .setView(input)
                        .setPositiveButton("Salvar", (d, w) -> {
                            String cname = sanitize(input.getText().toString().trim());
                            if (cname.isEmpty()) cname = "Char_" + System.currentTimeMillis();
                            String biggest = null; int maxLen = -1;
                            for (Map.Entry<String, byte[]> kv : models.entrySet()) {
                                if (kv.getValue().length > maxLen) { maxLen = kv.getValue().length; biggest = kv.getKey(); }
                            }
                            File dir = new File(new File(charsRoot, role), cname);
                            File animDir = new File(dir, "animations");
                            animDir.mkdirs();
                            String ext = (biggest != null && biggest.toLowerCase(Locale.ROOT).endsWith(".glb")) ? ".glb" : ".fbx";
                            writeBytes(new File(dir, "model" + ext), models.get(biggest));
                            int cnt = 0;
                            for (Map.Entry<String, byte[]> kv : models.entrySet()) {
                                if (kv.getKey().equals(biggest)) continue;
                                if (kv.getKey().toLowerCase(Locale.ROOT).endsWith(".fbx")) {
                                    String an = sanitize(kv.getKey().replaceAll("(?i)\\.fbx$", ""));
                                    if (writeBytes(new File(animDir, (an.isEmpty() ? "mov_" + cnt : an) + ".fbx"), kv.getValue())) cnt++;
                                }
                            }
                            Toast.makeText(this, cname + " importado (+ " + cnt + " mov.)!", Toast.LENGTH_SHORT).show();
                            notifyJs(role, cname);
                        })
                        .setNegativeButton("Cancelar", null)
                        .show();
            });
        }).start();
    }

    private void promptAndSaveSingle(byte[] bytes, String defName, String ext, String role) {
        EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_TEXT);
        input.setText(defName.isEmpty() ? "Personagem" : defName);
        new AlertDialog.Builder(this)
                .setTitle("Nome do Personagem (" + role + ")")
                .setView(input)
                .setPositiveButton("Salvar", (d, w) -> {
                    String cname = sanitize(input.getText().toString().trim());
                    if (cname.isEmpty()) cname = "Char_" + System.currentTimeMillis();
                    File dir = new File(new File(charsRoot, role), cname);
                    new File(dir, "animations").mkdirs();
                    new File(dir, "model.fbx").delete();
                    new File(dir, "model.glb").delete();
                    writeBytes(new File(dir, "model" + ext), bytes);
                    Toast.makeText(this, cname + " salvo!", Toast.LENGTH_SHORT).show();
                    notifyJs(role, cname);
                })
                .setNegativeButton("Cancelar", null)
                .show();
    }

    private void notifyJs(String role, String name) {
        runOnUiThread(() -> webView.evaluateJavascript(
                "if(window.refreshCharacters){window.refreshCharacters(" +
                        JSONObject.quote(role) + "," + JSONObject.quote(name) + ");}", null));
    }

    private class GameBridge {
        @JavascriptInterface
        public void importFromDownloads(String role, String targetChar) {
            runOnUiThread(() -> openDownloadPicker(role, targetChar));
        }

        @JavascriptInterface
        public String getCharactersJson() {
            JSONObject root = new JSONObject();
            try {
                for (String role : new String[]{"playable", "boss", "npc"}) {
                    JSONArray arr = new JSONArray();
                    File roleDir = new File(charsRoot, role);
                    File[] dirs = roleDir.listFiles();
                    if (dirs != null) {
                        Arrays.sort(dirs);
                        for (File d : dirs) {
                            if (!d.isDirectory()) continue;
                            File fbx = new File(d, "model.fbx");
                            File glb = new File(d, "model.glb");
                            String mf = fbx.exists() ? "model.fbx" : (glb.exists() ? "model.glb" : null);
                            if (mf == null) continue;
                            JSONObject o = new JSONObject();
                            o.put("name", d.getName());
                            o.put("modelFormat", mf.endsWith(".glb") ? "glb" : "fbx");
                            o.put("modelUrl", "https://" + HOST + "/chars/" + role + "/" + Uri.encode(d.getName()) + "/" + mf);
                            JSONArray anims = new JSONArray();
                            File aDir = new File(d, "animations");
                            if (aDir.exists() && aDir.listFiles() != null) {
                                File[] afs = aDir.listFiles();
                                Arrays.sort(afs);
                                for (File f : afs) {
                                    if (f.getName().toLowerCase(Locale.ROOT).endsWith(".fbx")) {
                                        JSONObject a = new JSONObject();
                                        a.put("name", f.getName().substring(0, f.getName().length() - 4));
                                        a.put("url", "https://" + HOST + "/chars/" + role + "/" + Uri.encode(d.getName()) + "/animations/" + Uri.encode(f.getName()));
                                        anims.put(a);
                                    }
                                }
                            }
                            o.put("animations", anims);
                            arr.put(o);
                        }
                    }
                    root.put(role, arr);
                }
            } catch (Exception e) { e.printStackTrace(); }
            return root.toString();
        }

        @JavascriptInterface
        public boolean deleteCharacter(String role, String name) {
            File target = new File(new File(charsRoot, sanitize(role)), sanitize(name));
            return deleteRec(target);
        }
    }

    private String getFileName(Uri uri) {
        String name = "personagem_" + System.currentTimeMillis() + ".glb";
        try (Cursor c = getContentResolver().query(uri, null, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (idx >= 0) name = c.getString(idx);
            }
        } catch (Exception ignored) {}
        return name;
    }

    private boolean writeBytes(File f, byte[] data) {
        try (FileOutputStream fos = new FileOutputStream(f)) { fos.write(data); return true; }
        catch (Exception e) { return false; }
    }

    private boolean deleteRec(File f) {
        if (f == null || !f.exists()) return false;
        if (f.isDirectory()) {
            File[] ch = f.listFiles();
            if (ch != null) for (File c : ch) deleteRec(c);
        }
        return f.delete();
    }

    private String sanitize(String raw) {
        return raw == null ? "" : raw.replaceAll("[^a-zA-Z0-9_\\- ]", "").trim();
    }

    private void enterFullscreen() {
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_FULLSCREEN);
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) enterFullscreen();
    }
}
