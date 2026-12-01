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
        // Lê o arquivo inteiro: available()/read() únicos podem trazer só um pedaço de um asset comprimido.
        try (InputStream in = getContext().getAssets().open("public/inject.js");
             java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
            script = out.toString("UTF-8");
        } catch (Exception e) {
            script = null;
        }
        diagNativo("nativo_load", "script=" + (script == null ? "null" : String.valueOf(script.length())));

        // Injeta o script no início de cada página do painel (igual ao iPhone).
        // O aviso de "página carregada" do Capacitor não chega no Android, por isso não dependemos dele.
        if (script != null) {
            final String js = script;
            getActivity().runOnUiThread(() -> {
                try {
                    if (androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.DOCUMENT_START_SCRIPT)) {
                        java.util.Set<String> origens = new java.util.HashSet<>(java.util.Arrays.asList(
                            "https://painel.atividadesanosiniciais.com.br",
                            "https://clientes.atividadesanosiniciais.com.br"));
                        androidx.webkit.WebViewCompat.addDocumentStartJavaScript(bridge.getWebView(), js, origens);
                        diagNativo("nativo_injecao", "document_start");
                        bridge.getWebView().reload();
                    } else {
                        diagNativo("nativo_injecao", "sem_suporte");
                    }
                } catch (Exception e) {
                    diagNativo("nativo_injecao", "erro=" + e);
                }
            });
        }
        bridge.addWebViewListener(new WebViewListener() {
            @Override
            public void onPageLoaded(WebView webView) {
                if (script == null) return;
                webView.evaluateJavascript(script, null);
                if (!diagPaginaEnviado) {
                    diagPaginaEnviado = true;
                    webView.evaluateJavascript(
                        "(function(){try{return 'rodou='+(!!window.__anosIniciaisApp)+' cap='+(!!window.Capacitor)+' plat='+(window.Capacitor&&Capacitor.getPlatform&&Capacitor.getPlatform())+' fm='+(!!(window.Capacitor&&Capacitor.Plugins&&Capacitor.Plugins.FirebaseMessaging))+' url='+location.pathname}catch(e){return 'erro='+e}})()",
                        valor -> diagNativo("nativo_pagina", valor));
                }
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

    private boolean diagPaginaEnviado = false;

    /** Diagnóstico enviado direto pelo Java (não depende do script nem da WebView). */
    private static final boolean DIAGNOSTICO = false;  // ligar só para investigar problemas no Android

    private void diagNativo(String etapa, String info) {
        if (!DIAGNOSTICO) return;
        new Thread(() -> {
            java.net.HttpURLConnection con = null;
            try {
                com.getcapacitor.JSObject dados = new com.getcapacitor.JSObject();
                dados.put("push_debug", etapa);
                dados.put("info", info == null ? "" : (info.length() > 300 ? info.substring(0, 300) : info));
                dados.put("versao", "nativo-" + android.os.Build.VERSION.SDK_INT);
                com.getcapacitor.JSObject corpo = new com.getcapacitor.JSObject();
                corpo.put("event_type", "app_open");
                corpo.put("event_data", dados);
                con = (java.net.HttpURLConnection) new java.net.URL("https://comercial.atividadesanosiniciais.com.br/api/public/app-track-event").openConnection();
                con.setRequestMethod("POST");
                con.setDoOutput(true);
                con.setConnectTimeout(15000);
                con.setReadTimeout(15000);
                con.setRequestProperty("Content-Type", "application/json");
                con.setRequestProperty("Origin", "https://painel.atividadesanosiniciais.com.br");
                try (java.io.OutputStream o = con.getOutputStream()) { o.write(corpo.toString().getBytes(StandardCharsets.UTF_8)); }
                con.getResponseCode();
            } catch (Exception ignored) {
            } finally {
                if (con != null) con.disconnect();
            }
        }).start();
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

    /** Lê e-mail e nome do Perfil do painel com o cookie de sessão da WebView (no Android o fetch do JS não leva a sessão). */
    @PluginMethod
    public void perfil(PluginCall call) {
        new Thread(() -> {
            java.net.HttpURLConnection con = null;
            try {
                String url = "https://painel.atividadesanosiniciais.com.br/perfil";
                con = (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
                String cookies = CookieManager.getInstance().getCookie(url);
                if (cookies != null) con.setRequestProperty("Cookie", cookies);
                con.setRequestProperty("User-Agent", "AnosIniciaisApp");
                con.setConnectTimeout(15000);
                con.setReadTimeout(15000);
                StringBuilder sb = new StringBuilder();
                try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.InputStreamReader(con.getInputStream(), StandardCharsets.UTF_8))) {
                    String linha;
                    while ((linha = r.readLine()) != null && sb.length() < 400_000) sb.append(linha).append('\n');
                }
                com.getcapacitor.JSObject ret = new com.getcapacitor.JSObject();
                ret.put("email", valorDoCampo(sb.toString(), "email"));
                ret.put("name", valorDoCampo(sb.toString(), "name"));
                ret.put("status", con.getResponseCode());
                ret.put("final", String.valueOf(con.getURL()));
                ret.put("tamanho", sb.length());
                ret.put("temCookie", cookies != null && !cookies.isEmpty());
                call.resolve(ret);
            } catch (Exception e) {
                call.reject("Falha ao ler o perfil", e);
            } finally {
                if (con != null) con.disconnect();
            }
        }).start();
    }

    /** POST JSON pelo app, só para a API do painel de automação. */
    @PluginMethod
    public void post(PluginCall call) {
        final String url = call.getString("url", "");
        final String corpo = call.getString("body", "{}");
        if (!url.startsWith("https://comercial.atividadesanosiniciais.com.br/api/public/")) { call.reject("URL não permitida"); return; }
        new Thread(() -> {
            java.net.HttpURLConnection con = null;
            try {
                con = (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
                con.setRequestMethod("POST");
                con.setDoOutput(true);
                con.setConnectTimeout(15000);
                con.setReadTimeout(15000);
                con.setRequestProperty("Content-Type", "application/json");
                con.setRequestProperty("Origin", "https://painel.atividadesanosiniciais.com.br");
                con.setRequestProperty("User-Agent", "AnosIniciaisApp Android");
                try (java.io.OutputStream o = con.getOutputStream()) { o.write(corpo.getBytes(StandardCharsets.UTF_8)); }
                int status = con.getResponseCode();
                com.getcapacitor.JSObject ret = new com.getcapacitor.JSObject();
                ret.put("status", status);
                ret.put("ok", status >= 200 && status < 300);
                call.resolve(ret);
            } catch (Exception e) {
                call.reject("Falha no envio", e);
            } finally {
                if (con != null) con.disconnect();
            }
        }).start();
    }

    private static String valorDoCampo(String html, String nome) {
        java.util.regex.Matcher tag = Pattern.compile("<input[^>]*name=[\"']" + nome + "[\"'][^>]*>", Pattern.CASE_INSENSITIVE).matcher(html);
        if (!tag.find()) return "";
        java.util.regex.Matcher v = Pattern.compile("value=[\"']([^\"']*)[\"']", Pattern.CASE_INSENSITIVE).matcher(tag.group());
        return v.find() ? android.text.Html.fromHtml(v.group(1), android.text.Html.FROM_HTML_MODE_LEGACY).toString().trim() : "";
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
