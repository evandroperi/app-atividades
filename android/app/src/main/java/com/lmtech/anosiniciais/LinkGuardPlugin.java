package com.lmtech.anosiniciais;

import android.app.DownloadManager;
import android.content.ActivityNotFoundException;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.database.Cursor;
import android.net.Uri;
import android.os.Environment;
import android.webkit.CookieManager;
import android.webkit.MimeTypeMap;
import android.webkit.URLUtil;
import android.webkit.WebView;
import android.widget.Toast;
import androidx.core.content.ContextCompat;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.WebViewListener;
import com.getcapacitor.annotation.CapacitorPlugin;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Injeta public/inject.js em cada página do painel (vitrine + notificações) e cuida dos downloads.
 * No Android a vitrine continua visível por padrão; para esconder,
 * mude ESCONDER_VITRINE em www/inject.js e BLOQUEAR_COMPRAS abaixo.
 */
@CapacitorPlugin(name = "LinkGuard")
public class LinkGuardPlugin extends Plugin {

    private static final boolean BLOQUEAR_COMPRAS = false;

    private static final Pattern HOSTS_DE_COMPRA = Pattern.compile(
        "(^|\\.)(seguro|checkout|pay|pagamento)\\.|kavoo|hotmart|eduzz|kiwify|doppus|mercadopago|pagseguro|^(www\\.)?atividadesanosiniciais\\.com\\.br$",
        Pattern.CASE_INSENSITIVE);

    private String script;
    /** Downloads iniciados pelo app: abrem sozinhos quando terminam. */
    private final Set<Long> pendentes = new HashSet<>();
    private BroadcastReceiver aoTerminar;

    @Override
    public void load() {
        try (InputStream in = getContext().getAssets().open("public/inject.js")) {
            byte[] buf = new byte[in.available()];
            int lidos = in.read(buf);
            script = new String(buf, 0, lidos, StandardCharsets.UTF_8);
        } catch (Exception e) {
            script = null;
        }
        bridge.addWebViewListener(new WebViewListener() {
            @Override
            public void onPageLoaded(WebView webView) {
                if (script != null) webView.evaluateJavascript(script, null);
            }
        });

        // Rede de segurança: qualquer download que chegue à WebView (link com download,
        // arquivo servido como anexo etc.) vai para o gerenciador de downloads.
        getActivity().runOnUiThread(() -> bridge.getWebView().setDownloadListener(
            (url, userAgent, contentDisposition, mimetype, contentLength) -> {
                String nome = URLUtil.guessFileName(url, contentDisposition, mimetype);
                baixar(url, nome, mimetype);
            }));

        aoTerminar = new BroadcastReceiver() {
            @Override
            public void onReceive(Context ctx, Intent intent) {
                long id = intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1);
                boolean nosso;
                synchronized (pendentes) { nosso = pendentes.remove(id); }
                if (nosso) abrirBaixado(id);
            }
        };
        ContextCompat.registerReceiver(getContext(), aoTerminar,
            new IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE), ContextCompat.RECEIVER_EXPORTED);
    }

    @Override
    protected void handleOnDestroy() {
        try { if (aoTerminar != null) getContext().unregisterReceiver(aoTerminar); } catch (Exception ignored) { }
    }

    /** Chamado pelo inject.js ao tocar num arquivo do material. */
    @PluginMethod
    public void openFile(PluginCall call) {
        String url = call.getString("url");
        if (url == null) { call.reject("URL inválida"); return; }
        if (baixar(url, call.getString("name", ""), null)) call.resolve();
        else call.reject("Não foi possível baixar");
    }

    private boolean baixar(String url, String nome, String mime) {
        try {
            Uri uri = Uri.parse(url);
            nome = nomeComExtensao(nome, uri);
            String tipo = mime;
            if (tipo == null || tipo.isEmpty() || "application/octet-stream".equals(tipo)) {
                String ext = MimeTypeMap.getFileExtensionFromUrl(nome);
                String porExt = ext == null ? null : MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext.toLowerCase());
                if (porExt != null) tipo = porExt;
            }
            DownloadManager.Request req = new DownloadManager.Request(uri);
            String cookies = CookieManager.getInstance().getCookie(url);
            if (cookies != null) req.addRequestHeader("Cookie", cookies);
            if (tipo != null) req.setMimeType(tipo);
            req.setTitle(nome);
            req.setDescription("Anos Iniciais");
            req.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
            req.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, nome);
            DownloadManager dm = (DownloadManager) getContext().getSystemService(Context.DOWNLOAD_SERVICE);
            long id = dm.enqueue(req);
            synchronized (pendentes) { pendentes.add(id); }
            acompanhar(id);
            aviso("Baixando " + nome + "… ele abre sozinho quando terminar");
            return true;
        } catch (Exception e) {
            aviso("Não foi possível baixar o arquivo. Tente de novo.");
            return false;
        }
    }

    /**
     * Plano B: alguns celulares não entregam o aviso de "download concluído" ao app.
     * Consulta o andamento a cada meio segundo (até 3 min) e abre o arquivo quando terminar.
     */
    private void acompanhar(final long id) {
        final android.os.Handler h = new android.os.Handler(android.os.Looper.getMainLooper());
        final long limite = System.currentTimeMillis() + 180_000;
        h.postDelayed(new Runnable() {
            @Override
            public void run() {
                synchronized (pendentes) { if (!pendentes.contains(id)) return; }  // o aviso já abriu
                int status = statusDe(id);
                if (status == DownloadManager.STATUS_SUCCESSFUL || status == DownloadManager.STATUS_FAILED) {
                    boolean nosso;
                    synchronized (pendentes) { nosso = pendentes.remove(id); }
                    if (nosso) abrirBaixado(id);
                    return;
                }
                if (System.currentTimeMillis() < limite) h.postDelayed(this, 500);
            }
        }, 500);
    }

    private int statusDe(long id) {
        try {
            DownloadManager dm = (DownloadManager) getContext().getSystemService(Context.DOWNLOAD_SERVICE);
            try (Cursor c = dm.query(new DownloadManager.Query().setFilterById(id))) {
                if (c != null && c.moveToFirst()) return c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS));
            }
        } catch (Exception ignored) { }
        return -1;
    }

    /** Garante nome válido e com a extensão do arquivo (ex.: .pdf), senão o celular não sabe abrir. */
    private static String nomeComExtensao(String nome, Uri uri) {
        String doLink = uri.getLastPathSegment();
        if (nome == null || nome.trim().isEmpty()) nome = doLink != null ? doLink : "arquivo";
        nome = nome.trim().replaceAll("[\\\\/:*?\"<>|\\n\\r\\t]", "-");
        String ext = "";
        if (doLink != null && doLink.lastIndexOf('.') > 0) ext = doLink.substring(doLink.lastIndexOf('.')).toLowerCase();
        if (!ext.isEmpty() && !nome.toLowerCase().endsWith(ext)) nome = nome + ext;
        if (nome.length() > 120) nome = nome.substring(0, 120 - ext.length()) + ext;
        return nome;
    }

    private void abrirBaixado(long id) {
        try {
            DownloadManager dm = (DownloadManager) getContext().getSystemService(Context.DOWNLOAD_SERVICE);
            int status = statusDe(id);
            if (status != DownloadManager.STATUS_SUCCESSFUL) {
                aviso("O download não terminou. Verifique a internet e tente de novo.");
                return;
            }
            Uri arquivo = dm.getUriForDownloadedFile(id);
            if (arquivo == null) return;
            Intent abrir = new Intent(Intent.ACTION_VIEW);
            abrir.setDataAndType(arquivo, dm.getMimeTypeForDownloadedFile(id));
            abrir.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            if (getActivity() != null) getActivity().startActivity(abrir);
            else getContext().startActivity(abrir);
        } catch (ActivityNotFoundException e) {
            aviso("Arquivo salvo em Downloads. Instale um leitor de PDF para abrir.");
        } catch (Exception e) {
            aviso("Arquivo salvo em Downloads.");
        }
    }

    private void aviso(String texto) {
        if (getActivity() == null) return;
        getActivity().runOnUiThread(() -> Toast.makeText(getContext(), texto, Toast.LENGTH_LONG).show());
    }

    @Override
    public Boolean shouldOverrideLoad(Uri url) {
        if (!BLOQUEAR_COMPRAS || url == null) return null;
        String host = url.getHost() == null ? "" : url.getHost();
        if (HOSTS_DE_COMPRA.matcher(host).find()) return true;
        if (url.getPath() != null && url.getPath().startsWith("/vitrine")) return true;
        return null;
    }
}
