/*
 * Script injetado pelo app (iOS e Android) em todas as páginas do painel.
 * - iPhone: esconde a Vitrine e bloqueia qualquer link de compra (exigência da Apple, regra 3.1.1).
 * - Android: por padrão mantém a vitrine (mude ESCONDER_VITRINE abaixo se quiser esconder também).
 * - Pede permissão de notificação e inscreve o aparelho no tópico "todos" (Firebase).
 */
(function () {
 // No Android o script entra no início da página, antes da ponte do app (Capacitor) existir.
 // Espera a ponte por até 5 s; sem ela (navegador comum), segue assim mesmo.
 function iniciarScript() {
  if (window.__anosIniciaisApp) return;
  window.__anosIniciaisApp = true;

  var Cap = window.Capacitor;
  var plataforma = (Cap && Cap.getPlatform && Cap.getPlatform()) || 'web';

  var ESCONDER_VITRINE = { ios: true, android: false }[plataforma] === true;

  // Endereços de compra/venda que não podem abrir dentro do app no iPhone.
  var HOSTS_DE_COMPRA = /(^|\.)(seguro|checkout|pay|pagamento)\.|kavoo|hotmart|eduzz|kiwify|doppus|mercadopago|pagseguro|^(www\.)?atividadesanosiniciais\.com\.br$/i;
  var TEXTOS_DE_COMPRA = /comprar|compre|adquir|desconto|oferta|vitrine/i;

  function hostDe(url) {
    try { return new URL(url, location.href).hostname; } catch (e) { return ''; }
  }
  function ehCompra(url) {
    if (!url) return false;
    var h = hostDe(url);
    if (HOSTS_DE_COMPRA.test(h)) return true;
    try { return /\/vitrine(\/|$|\?)/.test(new URL(url, location.href).pathname); } catch (e) { return false; }
  }

  // "Esqueci minha senha" → link novo de recuperação.
  var LINK_NOVA_SENHA = 'https://redirect.atividadesanosiniciais.com.br/r/6ed3c482-3255-4580-b780-9a3cf5f15243';
  function trocarLinkSenha() {
    var as = document.querySelectorAll('a');
    for (var i = 0; i < as.length; i++) {
      var a = as[i];
      if (/esqueci/i.test(a.textContent || '') || /refazersenha/i.test(a.getAttribute('href') || '')) {
        if (a.getAttribute('href') !== LINK_NOVA_SENHA) a.setAttribute('href', LINK_NOVA_SENHA);
        a.removeAttribute('target');
      }
    }
  }
  trocarLinkSenha();
  new MutationObserver(trocarLinkSenha).observe(document.documentElement, { childList: true, subtree: true });

  // Downloads: em vez de abrir o PDF por cima do app (sem como voltar),
  // o app baixa e mostra numa tela própria com "OK" e o botão de compartilhar/salvar.
  var ARQUIVO = /\.(pdf|pptx?|docx?|xlsx?|zip|png|jpe?g|mp3|mp4)(\?|#|$)/i;
  document.addEventListener('click', function (ev) {
    var LG = Cap && Cap.Plugins && Cap.Plugins.LinkGuard;
    if (!LG || !LG.openFile) return;
    var a = ev.target && ev.target.closest && ev.target.closest('a[href]');
    // No painel o link fica dentro de um <button> junto com o ícone do PDF:
    // tocar no ícone ou na borda do botão também precisa baixar.
    if (!a && ev.target && ev.target.closest) {
      var botao = ev.target.closest('button, .button, .all-button > *');
      if (botao) a = botao.querySelector('a[href]');
    }
    if (!a) return;
    var href = a.getAttribute('href') || '';
    if (!(a.hasAttribute('download') || ARQUIVO.test(href))) return;
    var abs;
    try { abs = new URL(href, location.href).href; } catch (e) { return; }
    if (!/^https?:/.test(abs)) return;
    ev.preventDefault();
    ev.stopImmediatePropagation();
    var nome = (a.getAttribute('download') || a.textContent || '').trim();
    LG.openFile({ url: abs, name: nome });
    if (window.__aaiDownload) window.__aaiDownload(nome);
  }, true);

  if (ESCONDER_VITRINE) {
    // 1) Se cair na página da vitrine, volta para Meus Materiais.
    if (/^\/vitrine/.test(location.pathname)) {
      location.replace('/meus-materiais');
      return;
    }

    // 2) Esconde menus, botões e links de compra.
    var css = document.createElement('style');
    css.textContent = 'a[href*="vitrine"], .aai-oculto { display: none !important; }';
    (document.head || document.documentElement).appendChild(css);

    function limpar(raiz) {
      var links = (raiz || document).querySelectorAll('a[href], button');
      for (var i = 0; i < links.length; i++) {
        var el = links[i];
        var href = el.getAttribute('href');
        var compra = (href && ehCompra(href)) ||
          (el.tagName === 'BUTTON' && TEXTOS_DE_COMPRA.test(el.textContent || ''));
        if (compra) {
          var alvo = el.closest('li') || el;
          alvo.classList.add('aai-oculto');
        }
      }
    }
    limpar(document);
    new MutationObserver(function () { limpar(document); })
      .observe(document.documentElement, { childList: true, subtree: true });

    // 3) Bloqueia cliques e window.open para endereços de compra.
    document.addEventListener('click', function (ev) {
      var a = ev.target && ev.target.closest && ev.target.closest('a[href]');
      if (a && ehCompra(a.getAttribute('href'))) {
        ev.preventDefault();
        ev.stopImmediatePropagation();
      }
    }, true);
    var abrirOriginal = window.open;
    window.open = function (url) {
      if (ehCompra(url)) return null;
      return abrirOriginal.apply(window, arguments);
    };
  }

  // ===== Central de notificações (Lovable "Automação") =====
  var API = 'https://comercial.atividadesanosiniciais.com.br/api/public/';
  var VERSAO_APP = '1.4.1';
  var naLogin = /^\/login/.test(location.pathname);

  function ls(k, v) {
    try { if (v === undefined) return localStorage.getItem(k); if (v === null) localStorage.removeItem(k); else localStorage.setItem(k, v); } catch (e) { return null; }
  }
  function ss(k, v) {
    try { if (v === undefined) return sessionStorage.getItem(k); sessionStorage.setItem(k, v); } catch (e) { return null; }
  }
  function postar(caminho, corpo) {
    // Android: envia pelo app (o fetch da WebView para o painel de automação não sai).
    var LGn = Cap && Cap.Plugins && Cap.Plugins.LinkGuard;
    if (plataforma === 'android' && LGn && LGn.post) {
      return LGn.post({ url: API + caminho, body: JSON.stringify(corpo) }).catch(function () {});
    }
    try {
      return fetch(API + caminho, {
        method: 'POST', headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify(corpo)
      }).catch(function () {});
    } catch (e) { return Promise.resolve(); }
  }

  // Diagnóstico Android que não depende de saber o e-mail.
  var DIAGNOSTICO = false;  // ligar só para investigar problemas no Android
  function diagDireto(etapa, info) {
    if (!DIAGNOSTICO || plataforma !== 'android') return;
    var corpo = { event_type: 'app_open', event_data: { push_debug: etapa, info: String(info || '').slice(0, 300), versao: VERSAO_APP, pagina: location.pathname.slice(0, 60) } };
    if (ls('aai_email')) corpo.email = ls('aai_email');
    postar('app-track-event', corpo);
  }

  // Saiu da conta: esquece quem era.
  if (/^\/logout/.test(location.pathname)) { ls('aai_email', null); ls('aai_nome', null); ls('aai_reg', null); }
  if (naLogin) {
    ss('aai_estava_login', '1');
    // Guarda o e-mail digitado no login (plano B para identificar a conta).
    document.addEventListener('submit', function (ev) {
      var campo = ev.target && ev.target.querySelector && ev.target.querySelector('input[type=email], input[name=email], input[name=login], input[name=usuario]');
      var v = campo && (campo.value || '').trim().toLowerCase();
      if (v && v.indexOf('@') > 0) { ls('aai_email', v); ls('aai_nome', null); }
    }, true);
  }

  // E-mail da cliente logada (lido do Perfil, guardado no aparelho).
  function obterEmail() {
    var guardado = ls('aai_email');
    if (guardado && (ls('aai_nome') || ss('aai_perfil_lido') === '1')) return Promise.resolve(guardado);
    ss('aai_perfil_lido', '1');
    // Android: a leitura do Perfil é feita pelo app (o fetch daqui não leva a sessão).
    var LGp = Cap && Cap.Plugins && Cap.Plugins.LinkGuard;
    if (plataforma === 'android' && LGp && LGp.perfil) {
      return LGp.perfil().then(function (p) {
        var email = p && (p.email || '').trim().toLowerCase();
        diagDireto('perfil', 'status=' + (p && p.status) + ' final=' + (p && p.final) + ' tamanho=' + (p && p.tamanho) + ' cookie=' + (p && p.temCookie) + ' email=' + (email ? 'sim' : 'nao'));
        if (p && p.name) ls('aai_nome', String(p.name).slice(0, 120));
        if (email && email.indexOf('@') > 0) { ls('aai_email', email); return email; }
        return guardado || null;
      }).catch(function (e) { diagDireto('perfil_erro', e && (e.message || e.code)); return guardado || null; });
    }
    return fetch('/perfil', { credentials: 'include' }).then(function (r) { return r.text(); }).then(function (html) {
      var d = new DOMParser().parseFromString(html, 'text/html');
      var campo = d.querySelector('input[name=email]');
      var campoNome = d.querySelector('input[name=name]');
      var email = campo && (campo.value || '').trim().toLowerCase();
      var nome = campoNome && (campoNome.value || '').trim();
      if (nome) ls('aai_nome', nome.slice(0, 120));
      if (email && email.indexOf('@') > 0) { ls('aai_email', email); return email; }
      return guardado || null;
    }).catch(function () { return guardado || null; });
  }

  var tokenFcm = null;
  function evento(tipo, dados) {
    if (naLogin) return;
    obterEmail().then(function (email) {
      if (!email) return;
      var corpo = { email: email, event_type: tipo, event_data: dados || {} };
      if (tokenFcm) corpo.fcm_token = tokenFcm;
      postar('app-track-event', corpo);
    });
  }

  // Lembra o nome do material ao tocar no card (a página do material não mostra o nome).
  document.addEventListener('click', function (ev) {
    var a = ev.target && ev.target.closest && ev.target.closest('a[href*="visualizar-material"]');
    if (!a) return;
    var card = a.closest('.card') || a.parentElement;
    var img = card && card.querySelector('img');
    var id = (a.getAttribute('href') || '').split('/').pop();
    if (img && img.alt && id) ss('aai_mat_' + id, img.alt);
  }, true);

  function materialAtual() {
    var m = location.pathname.match(/visualizar-material\/(\d+)/);
    if (!m) return null;
    return { material_id: m[1], material_name: ss('aai_mat_' + m[1]) || '' };
  }

  // Downloads também viram evento (chamado pelo handler de arquivos acima).
  window.__aaiDownload = function (nomeArquivo) {
    var dados = materialAtual() || {};
    dados.file_name = nomeArquivo || '';
    evento('file_download', dados);
  };

  function iniciarNotificacoes() {
    var FM = Cap && Cap.Plugins && Cap.Plugins.FirebaseMessaging;
    if (naLogin) return;

    // Eventos de navegação
    if (ss('aai_aberto') !== '1') { ss('aai_aberto', '1'); evento('app_open', {}); }
    if (ss('aai_estava_login') === '1') { ss('aai_estava_login', '0'); evento('login', {}); }
    var mat = materialAtual();
    if (mat) evento('material_view', mat);

    if (!FM) {
      diagDireto('sem_plugin', Object.keys((Cap && Cap.Plugins) || {}).join(','));
      return;
    }

    FM.addListener('notificationActionPerformed', function (ev) {
      var url = ev && ev.notification && ev.notification.data && ev.notification.data.url;
      if (!url) return;
      if (ESCONDER_VITRINE && ehCompra(url)) return;   // iPhone: link de compra não abre (regra da Apple)
      // Páginas do painel abrem dentro do app; outros links (WhatsApp, Instagram...) abrem fora.
      if (hostDe(url) === location.hostname) { location.href = url; return; }
      // Fora do painel: abre no Safari/WhatsApp. No iPhone usa o método nativo, que espera o app
      // terminar de abrir (ao tocar na notificação o app ainda não está ativo e o link se perdia).
      var LG = Cap && Cap.Plugins && Cap.Plugins.LinkGuard;
      if (LG && LG.openExternal && plataforma === 'ios') {
        LG.openExternal({ url: url }).catch(function () { location.href = url; });
      } else {
        location.href = url;
      }
    });

    // Diagnóstico no Android: registra cada etapa do cadastro de notificações (1x por abertura).
    function diag(etapa, info) {
      if (plataforma !== 'android') return;
      diagDireto(etapa, info);
    }

    FM.checkPermissions().then(function (atual) {
      diag('permissao_atual', atual && atual.receive);
      if (atual && atual.receive === 'granted') return atual;
      return FM.requestPermissions();
    }).then(function (r) {
      diag('permissao_resultado', r && r.receive);
      if (!r || r.receive !== 'granted') return;
      if (ls('aai_push_ok') !== '1') {
        FM.subscribeToTopic({ topic: 'todos' }).then(function () {
          return FM.subscribeToTopic({ topic: plataforma });
        }).then(function () { ls('aai_push_ok', '1'); }).catch(function () {});
      }
      return FM.getToken().then(function (res) {
        tokenFcm = res && res.token;
        diag('token', tokenFcm ? 'ok' : 'vazio');
        if (!tokenFcm) return;
        return obterEmail().then(function (email) {
          if (!email) return;
          // Registra no máximo 1x por dia, ou quando mudar o aparelho/cliente.
          var chave = email + '|' + (ls('aai_nome') || '') + '|' + tokenFcm + '|' + new Date().toISOString().slice(0, 10);
          if (ls('aai_reg') === chave) return;
          var corpo = { email: email, fcm_token: tokenFcm, platform: plataforma, app_version: VERSAO_APP };
          if (ls('aai_nome')) corpo.name = ls('aai_nome');
          return postar('app-register-device', corpo).then(function (resp) {
            diag('cadastro', resp ? resp.status : 'sem resposta');
            if (resp && resp.ok) ls('aai_reg', chave);
          });
        });
      });
    }).catch(function (e) { diag('erro', (e && (e.message || e.code)) || e); });
  }
  // No Android o script entra depois do carregamento: roda já se o DOM estiver pronto.
  var iniciou = false;
  function iniciarUmaVez() {
    if (iniciou) return; iniciou = true;
    diagDireto('inicio', 'login=' + naLogin + ' plugins=' + Object.keys((Cap && Cap.Plugins) || {}).join(','));
    try { iniciarNotificacoes(); } catch (e) { diagDireto('excecao', e && e.message || e); }
  }
  if (document.readyState !== 'loading') iniciarUmaVez();
  else document.addEventListener('DOMContentLoaded', iniciarUmaVez);
 }
 (function esperar(t) {
  var C = window.Capacitor;
  if ((C && C.getPlatform && C.Plugins) || t >= 100) iniciarScript();
  else setTimeout(function () { esperar(t + 1); }, 50);
 })(0);
})();
