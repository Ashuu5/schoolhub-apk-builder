package com.schoolhub.app;

import android.app.Activity;
import android.app.DownloadManager;
import android.content.ContentValues;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.print.PrintAttributes;
import android.print.PrintDocumentAdapter;
import android.print.PrintManager;
import android.provider.MediaStore;
import android.provider.Settings;import android.util.Base64;
import android.webkit.CookieManager;
import android.webkit.PermissionRequest;
import android.webkit.JavascriptInterface;
import android.webkit.URLUtil;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;
import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;

public class MainActivity extends Activity {
    private WebView webView;
    private ValueCallback<Uri[]> filePathCallback;
    private static final int FILE_CHOOSER_REQ = 1001;
    private static final int NOTIF_PERM_REQ = 1002;
    private PermissionRequest pendingWebPermission;
    private static final int AUDIO_PERM_REQ = 1003;
   private static final int SAVE_FILE_REQ = 1004;
    private static final int INSTALL_PERM_REQ = 1005;
    private byte[] pendingSaveBytes;
    private long pendingApkDownloadId = -1;
    private Uri pendingInstallUri;
    private BroadcastReceiver apkReceiver;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setStatusBarColor(Color.parseColor("#19472F"));

        AlertJobService.ensureChannel(this);
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, NOTIF_PERM_REQ);
        }

        webView = new WebView(this);
        setContentView(webView);

        String portalUrl = getString(R.string.portal_url);
        String openUrl = getIntent() != null ? getIntent().getStringExtra("open_url") : null;
        if (openUrl != null && !openUrl.trim().isEmpty()) portalUrl = openUrl.trim();
        final String portalHost = Uri.parse(portalUrl).getHost();

        WebSettings ws = webView.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        ws.setDatabaseEnabled(true);
        ws.setAllowFileAccess(true);
        ws.setAllowContentAccess(true);
        ws.setUseWideViewPort(true);
        ws.setLoadWithOverviewMode(true);
        ws.setMediaPlaybackRequiresUserGesture(false);

        CookieManager.getInstance().setAcceptCookie(true);
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true);

        webView.addJavascriptInterface(new AndroidBridge(), "Android");

        webView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri uri = request.getUrl();
                String scheme = uri.getScheme() != null ? uri.getScheme().toLowerCase() : "";
                String host = uri.getHost() != null ? uri.getHost().toLowerCase() : "";
                if ((scheme.equals("http") || scheme.equals("https")) && portalHost != null && host.equalsIgnoreCase(portalHost)) {
                    return false;
                }
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW, uri));
                } catch (Exception e) {
                    Toast.makeText(MainActivity.this, "Cannot open link", Toast.LENGTH_SHORT).show();
                }
                return true;
            }
        });

        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView wv, ValueCallback<Uri[]> cb, FileChooserParams params) {
                if (filePathCallback != null) filePathCallback.onReceiveValue(null);
                filePathCallback = cb;
                try {
                    Intent i = params.createIntent();
                    startActivityForResult(i, FILE_CHOOSER_REQ);
                } catch (Exception e) {
                    try {
                        Intent fallback = new Intent(Intent.ACTION_GET_CONTENT);
                        fallback.addCategory(Intent.CATEGORY_OPENABLE);
                        fallback.setType("*/*");
                        startActivityForResult(Intent.createChooser(fallback, "Select File"), FILE_CHOOSER_REQ);
                    } catch (Exception ex) {
                        filePathCallback = null;
                        return false;
                    }
                }
                return true;
            }

            @Override
            public void onPermissionRequest(final PermissionRequest request) {
                runOnUiThread(() -> {
                    String[] res = request.getResources();
                    boolean wantsAudio = false;
                    for (String r : res) {
                        if (PermissionRequest.RESOURCE_AUDIO_CAPTURE.equals(r)) wantsAudio = true;
                    }
                    if (wantsAudio) {
                        if (Build.VERSION.SDK_INT >= 23 && checkSelfPermission("android.permission.RECORD_AUDIO") != PackageManager.PERMISSION_GRANTED) {
                            if (pendingWebPermission != null) {
                                try { pendingWebPermission.deny(); } catch (Exception ignored) {}
                            }
                            pendingWebPermission = request;
                            requestPermissions(new String[]{"android.permission.RECORD_AUDIO"}, AUDIO_PERM_REQ);
                        } else {
                            request.grant(res);
                        }
                    } else {
                        request.deny();
                    }
                });
            }
       });

       webView.setDownloadListener((url, userAgent, contentDisposition, mimetype, contentLength) -> {
            if (url != null && (url.startsWith("http://") || url.startsWith("https://"))) {
                String fn = URLUtil.guessFileName(url, contentDisposition, mimetype);
                String uHost = Uri.parse(url).getHost();
                if (portalHost != null && uHost != null && uHost.equalsIgnoreCase(portalHost) && !fn.toLowerCase().endsWith(".apk")) {
                    String safeFn = fn.replace("'", "");
                    String safeMime = (mimetype != null ? mimetype : "application/octet-stream").replace("'", "");
                    String js = "(function(){fetch('" + url.replace("'", "") + "').then(function(r){return r.blob();}).then(function(b){var fr=new FileReader();fr.onloadend=function(){window.Android.saveBase64File('" + safeFn + "',b.type||'" + safeMime + "',fr.result);};fr.readAsDataURL(b);});})();";
                    webView.evaluateJavascript(js, null);
                } else {
                    DownloadManager.Request req = new DownloadManager.Request(Uri.parse(url));
                    req.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
                    req.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, fn);
                    DownloadManager dm = (DownloadManager) getSystemService(DOWNLOAD_SERVICE);
                    if (dm != null) dm.enqueue(req);
                    Toast.makeText(this, "Downloading " + fn, Toast.LENGTH_SHORT).show();
                }
            } else if (url != null && url.startsWith("data:")) {         String fn = URLUtil.guessFileName(url, contentDisposition, mimetype);
                saveBase64ToDownloads(fn, mimetype != null ? mimetype : "application/octet-stream", url);
            } else if (url != null && url.startsWith("blob:")) {
                String fn = URLUtil.guessFileName(url, contentDisposition, mimetype);
                String safeFn = fn.replace("'", "");
                String safeMime = (mimetype != null ? mimetype : "application/octet-stream").replace("'", "");
                String js = "(function(){fetch('" + url.replace("'", "") + "').then(function(r){return r.blob();}).then(function(b){var fr=new FileReader();fr.onloadend=function(){window.Android.saveBase64File('" + safeFn + "',b.type||'" + safeMime + "',fr.result);};fr.readAsDataURL(b);});})();";
                webView.evaluateJavascript(js, null);
            }
        });

        SharedPreferences sp = getSharedPreferences("sf_push", MODE_PRIVATE);
       if (!sp.getString("role", "").isEmpty()) {
            AlertJobService.schedule(this);
            AlertLiveService.start(this);
        }

       apkReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context ctx, Intent intent) {
                long id = intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1);
                if (id != -1 && id == pendingApkDownloadId) {
                    pendingApkDownloadId = -1;
                    DownloadManager dm = (DownloadManager) getSystemService(DOWNLOAD_SERVICE);
                    if (dm == null) return;
                    DownloadManager.Query q = new DownloadManager.Query().setFilterById(id);
                    try (Cursor c = dm.query(q)) {
                        if (c != null && c.moveToFirst()) {
                            int st = c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS));
                            if (st == DownloadManager.STATUS_SUCCESSFUL) {
                                Uri apkUri = dm.getUriForDownloadedFile(id);
                                if (apkUri != null) launchApkInstall(apkUri);
                            } else {
                                Toast.makeText(MainActivity.this, "Update download failed", Toast.LENGTH_SHORT).show();
                            }
                        }
                    } catch (Exception ignored) {}
                }
            }
        };
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(apkReceiver, new IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE), Context.RECEIVER_EXPORTED);
        } else {
            registerReceiver(apkReceiver, new IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE));
        }

        webView.loadUrl(portalUrl);
    }

    private void launchApkInstall(Uri apkUri) {
        if (Build.VERSION.SDK_INT >= 26 && !getPackageManager().canRequestPackageInstalls()) {
            pendingInstallUri = apkUri;
            Intent pIntent = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + getPackageName()));
            startActivityForResult(pIntent, INSTALL_PERM_REQ);
            Toast.makeText(this, "Allow install permission to update app", Toast.LENGTH_LONG).show();
            return;
        }
        try {
            Intent inst = new Intent(Intent.ACTION_VIEW);
            inst.setDataAndType(apkUri, "application/vnd.android.package-archive");
            inst.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(inst);
        } catch (Exception e) {
            Toast.makeText(this, "Install error: " + e.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    protected void onDestroy() {
        if (apkReceiver != null) {
            try { unregisterReceiver(apkReceiver); } catch (Exception ignored) {}
        }
        super.onDestroy();
    }

  private void saveBase64ToDownloads(String fileName, String mimeType, String dataUrl) {
        try {
            String clean = dataUrl.contains(",") ? dataUrl.substring(dataUrl.indexOf(",") + 1) : dataUrl;
            final byte[] bytes = Base64.decode(clean, Base64.DEFAULT);
            final String fn = (fileName == null || fileName.trim().isEmpty()) ? ("SchoolField_" + System.currentTimeMillis()) : fileName.trim();
            final String mt = (mimeType != null && !mimeType.trim().isEmpty()) ? mimeType.trim() : "*/*";
            runOnUiThread(() -> {
                pendingSaveBytes = bytes;
                try {
                    Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
                    intent.addCategory(Intent.CATEGORY_OPENABLE);
                    intent.setType(mt);
                    intent.putExtra(Intent.EXTRA_TITLE, fn);
                    startActivityForResult(intent, SAVE_FILE_REQ);
                } catch (Exception ex) {
                    try {
                        Intent fallback = new Intent(Intent.ACTION_CREATE_DOCUMENT);
                        fallback.addCategory(Intent.CATEGORY_OPENABLE);
                        fallback.setType("*/*");
                        fallback.putExtra(Intent.EXTRA_TITLE, fn);
                        startActivityForResult(fallback, SAVE_FILE_REQ);
                    } catch (Exception ex2) {
                        pendingSaveBytes = null;
                        Toast.makeText(this, "Cannot open file picker: " + ex2.getMessage(), Toast.LENGTH_SHORT).show();
                    }
                }
            });
        } catch (Exception e) {
            runOnUiThread(() -> Toast.makeText(this, "Save failed: " + e.getMessage(), Toast.LENGTH_SHORT).show());
        }
    }    public class AndroidBridge {
        @JavascriptInterface
        public void registerPush(String role, String schoolSlug, String userKey) {
            String rawPortal = getString(R.string.portal_url);
            Uri u = Uri.parse(rawPortal);
            String baseUrl = u.getScheme() + "://" + u.getAuthority();
            getSharedPreferences("sf_push", MODE_PRIVATE).edit()
                .putString("base_url", baseUrl)
                .putString("role", role != null ? role : "")
                .putString("school_slug", schoolSlug != null ? schoolSlug : "default")
                .putString("user_key", userKey != null ? userKey : "")
                .apply();
            AlertJobService.schedule(MainActivity.this);
            AlertLiveService.start(MainActivity.this);
        }

        @JavascriptInterface
        public void showNotification(String title, String body) {
            AlertJobService.showSystemNotification(
                MainActivity.this,
                title != null ? title : "SchoolField",
                body != null ? body : "",
                getString(R.string.portal_url),
                (int) (System.currentTimeMillis() & 0x7fffffff)
            );
        }

       @JavascriptInterface
        public void saveBase64File(String fileName, String mimeType, String dataUrl) {
            saveBase64ToDownloads(fileName, mimeType != null ? mimeType : "application/octet-stream", dataUrl);
        }

        @JavascriptInterface
        public void installApkUpdate(final String apkUrl) {
            runOnUiThread(() -> {
                try {
                    File old = new File(getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "schoolfield_update.apk");
                    if (old.exists()) old.delete();
                    DownloadManager dm = (DownloadManager) getSystemService(DOWNLOAD_SERVICE);
                    if (dm == null) return;
                    DownloadManager.Request req = new DownloadManager.Request(Uri.parse(apkUrl));
                    req.setTitle(getString(R.string.app_name) + " Update");
                    req.setDescription("Downloading app update...");
                    req.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE);
                    req.setDestinationInExternalFilesDir(MainActivity.this, Environment.DIRECTORY_DOWNLOADS, "schoolfield_update.apk");
                    pendingApkDownloadId = dm.enqueue(req);
                    Toast.makeText(MainActivity.this, "Downloading update...", Toast.LENGTH_SHORT).show();
                } catch (Exception e) {
                    Toast.makeText(MainActivity.this, "Update error: " + e.getMessage(), Toast.LENGTH_SHORT).show();
                }
            });
        }
        @JavascriptInterface
        public void printPage(final String jobName) {
            runOnUiThread(() -> {
                try {
                    PrintManager pm = (PrintManager) getSystemService(PRINT_SERVICE);
                    if (pm != null && webView != null) {
                        String title = (jobName != null && !jobName.trim().isEmpty()) ? jobName : getString(R.string.app_name);
                        PrintDocumentAdapter adapter = webView.createPrintDocumentAdapter(title);
                        pm.print(title, adapter, new PrintAttributes.Builder().build());
                    }
                } catch (Exception e) {
                    Toast.makeText(MainActivity.this, "Print error: " + e.getMessage(), Toast.LENGTH_SHORT).show();
                }
            });
        }

        @JavascriptInterface
        public void printPageWithSize(final String jobName, final String paperSize) {
            runOnUiThread(() -> {
                try {
                    PrintManager pm = (PrintManager) getSystemService(PRINT_SERVICE);
                    if (pm != null && webView != null) {
                        String title = (jobName != null && !jobName.trim().isEmpty()) ? jobName : getString(R.string.app_name);
                        PrintDocumentAdapter adapter = webView.createPrintDocumentAdapter(title);
                        PrintAttributes.Builder pb = new PrintAttributes.Builder();
                        String sz = paperSize != null ? paperSize.toLowerCase() : "a4";
                        if (sz.contains("58")) pb.setMediaSize(new PrintAttributes.MediaSize("THERMAL_58", "58mm Thermal", 2283, 11000));
                        else if (sz.contains("80")) pb.setMediaSize(new PrintAttributes.MediaSize("THERMAL_80", "80mm Thermal", 3150, 11000));
                        else if (sz.contains("a5")) pb.setMediaSize(PrintAttributes.MediaSize.ISO_A5);
                        else pb.setMediaSize(PrintAttributes.MediaSize.ISO_A4);
                        pm.print(title, adapter, pb.build());
                    }
                } catch (Exception e) {
                    Toast.makeText(MainActivity.this, "Print error: " + e.getMessage(), Toast.LENGTH_SHORT).show();
                }
            });
        }

        @JavascriptInterface
        public void shareImage(String dataUrl, String caption) {
            try {
                String clean = dataUrl.contains(",") ? dataUrl.substring(dataUrl.indexOf(",") + 1) : dataUrl;
                byte[] bytes = Base64.decode(clean, Base64.DEFAULT);
                ContentValues cv = new ContentValues();
                cv.put(MediaStore.Images.Media.DISPLAY_NAME, "SchoolField_" + System.currentTimeMillis() + ".png");
                cv.put(MediaStore.Images.Media.MIME_TYPE, "image/png");
                if (Build.VERSION.SDK_INT >= 29) {
                    cv.put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/SchoolField");
                }
                Uri imgUri = getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv);
                if (imgUri != null) {
                    try (OutputStream os = getContentResolver().openOutputStream(imgUri)) {
                        if (os != null) os.write(bytes);
                    }
                    Intent share = new Intent(Intent.ACTION_SEND);
                    share.setType("image/png");
                    share.putExtra(Intent.EXTRA_STREAM, imgUri);
                    if (caption != null && !caption.isEmpty()) share.putExtra(Intent.EXTRA_TEXT, caption);
                    share.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    startActivity(Intent.createChooser(share, "Share Result Image"));
                }
            } catch (Exception e) {
                runOnUiThread(() -> Toast.makeText(MainActivity.this, "Share failed: " + e.getMessage(), Toast.LENGTH_SHORT).show());
            }
        }
    }

   @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == FILE_CHOOSER_REQ && filePathCallback != null) {
            Uri[] results = WebChromeClient.FileChooserParams.parseResult(resultCode, data);
            filePathCallback.onReceiveValue(results);
            filePathCallback = null;
      } else if (requestCode == SAVE_FILE_REQ) {
            if (resultCode == RESULT_OK && data != null && data.getData() != null && pendingSaveBytes != null) {
                Uri uri = data.getData();
                try (OutputStream os = getContentResolver().openOutputStream(uri)) {
                    if (os != null) os.write(pendingSaveBytes);
                    String pathHint = uri.getLastPathSegment() != null ? uri.getLastPathSegment() : "Selected Folder";
                    Toast.makeText(this, "Saved: " + pathHint, Toast.LENGTH_LONG).show();
                } catch (Exception e) {
                    Toast.makeText(this, "Save failed: " + e.getMessage(), Toast.LENGTH_SHORT).show();
                }
            }
           pendingSaveBytes = null;
        } else if (requestCode == INSTALL_PERM_REQ) {
            if (Build.VERSION.SDK_INT >= 26 && getPackageManager().canRequestPackageInstalls() && pendingInstallUri != null) {
                Uri u = pendingInstallUri;
                pendingInstallUri = null;
                launchApkInstall(u);
            }
        }    }    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == AUDIO_PERM_REQ && pendingWebPermission != null) {
            if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                pendingWebPermission.grant(pendingWebPermission.getResources());
            } else {
                pendingWebPermission.deny();
                Toast.makeText(this, "Microphone permission denied", Toast.LENGTH_SHORT).show();
            }
            pendingWebPermission = null;
        }
    }
    @Override
    public void onBackPressed() {
        if (webView != null && webView.canGoBack()) {
            webView.goBack();
        } else {
            super.onBackPressed();
        }
    }
}
