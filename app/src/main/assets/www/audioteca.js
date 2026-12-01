/* MiVibra TV — Audiolibros y pódcast propios: el superadministrador publica carpetas de sus servidores
   (Google Drive, MEGA, MediaFire, Internet Archive, Dropbox…) con archivos de audio y todos los usuarios los escuchan.
   Cada subcarpeta es una obra o un programa; cada archivo, un capítulo. Se guarda en la nube como las otras tiendas
   (app/audio en trozos). Se ve en MiVibra Podcast › Audiolibros MiVibra / Pódcast MiVibra. */
(function () {
  var MV = window.MV, S = MV.S, esc = MV.esc;
  var AUD = /\.(mp3|m4a|m4b|aac|ogg|oga|opus|flac|wav)$/i;
  var ST = { serie: '', busy: false };
  function isAdmin() { return MV.acct && MV.acct.isAdmin && MV.acct.isAdmin(); }
  function raw() {
    var l = MV.acct && MV.acct.partItems ? MV.acct.partItems('audio') : null, c = MV.acct && MV.acct.config;
    if (!l && c && Array.isArray(c.audioExtra)) l = c.audioExtra;
    if (Array.isArray(l)) { MV.save('audioExtra', l); return l; }
    var m = MV.load('audioExtra', []); return Array.isArray(m) ? m : [];
  }
  function natural(a, b) { return String(a).localeCompare(String(b), 'es', { numeric: true, sensitivity: 'base' }); }
  function seriesOf(kind) {
    var by = {};
    raw().forEach(function (x) { if ((x.tipo || 'audiolibro') !== kind) return; (by[x.serie || 'Sin título'] = by[x.serie || 'Sin título'] || []).push(x); });
    return Object.keys(by).sort(natural).map(function (k) { return { name: k, items: by[k].sort(function (a, b) { return natural(a.titulo, b.titulo); }) }; });
  }
  function track(x) { return { kind: 'music', title: x.titulo, artist: x.serie || '', sub: x.serie || '', art: x.cover || '', url: x.url, src: function () { return MV.musicSrc ? MV.musicSrc({ u: x.url, f: x.archivo || x.titulo }) : Promise.resolve(x.url); } }; }

  /** Contenido de la pestaña (lo llama podcast.js) */
  MV.audiotecaView = function (kind) {
    var word = kind === 'podcast' ? 'pódcast' : 'audiolibros';
    var head = isAdmin() ? '<div class="btns" style="margin:0 0 12px"><button class="btn ghost sm f" data-act="atPublish" data-arg="' + kind + '">+ Publicar carpeta de ' + word + '</button></div>' : '';
    var list = seriesOf(kind);
    if (ST.serie) {
      var sr = list.filter(function (s) { return s.name === ST.serie; })[0];
      if (sr) {
        return head + '<div class="btns" style="margin:0 0 10px"><button class="btn ghost sm f" data-act="atBack">‹ Volver</button><button class="btn sm f" data-act="atPlay" data-arg="0">▶ Escuchar desde el inicio</button></div>' +
          '<div class="panel glass"><h2>' + esc(sr.name) + '</h2><p class="muted">' + sr.items.length + (sr.items.length === 1 ? ' capítulo' : ' capítulos') + '</p>' +
          sr.items.map(function (x, i) {
            return '<div class="line"><div class="t"><b>' + esc(x.titulo) + '</b></div><button class="btn ghost sm f" data-act="atPlay" data-arg="' + i + '">▶</button>' +
              (isAdmin() ? '<button class="btn ghost sm f" data-act="atDel" data-arg="' + esc(x.id) + '" aria-label="Quitar">✕</button>' : '') + '</div>';
          }).join('') + '</div>';
      }
      ST.serie = '';
    }
    if (!list.length) return head + '<div class="empty glass"><p class="muted">Todavía no hay ' + word + ' de MiVibra.' + (isAdmin() ? ' Publica una carpeta de tus servidores: cada subcarpeta queda como una obra y cada archivo de audio como un capítulo.' : '') + '</p></div>';
    return head + '<div class="lb-grid">' + list.map(function (s) {
      return '<button class="lb-card f" data-act="atOpen" data-arg="' + esc(s.name) + '"><span class="lb-cv" style="--h:' + MV.hue(s.name) + ';display:flex;align-items:center;justify-content:center;aspect-ratio:1;border-radius:14px;background:linear-gradient(135deg,var(--h),#111);font:800 34px var(--ui);color:#fff">' + esc(MV.mono ? MV.mono(s.name) : s.name.slice(0, 2)) + '</span><span><b>' + esc(s.name) + '</b><small>' + s.items.length + ' capítulos</small></span></button>';
    }).join('') + '</div>';
  };

  function publish(kind) {
    MV.modal('<h2>Publicar ' + (kind === 'podcast' ? 'pódcast' : 'audiolibros') + '</h2><p class="muted">Pega el enlace de una carpeta compartida (Google Drive, MEGA, MediaFire, Dropbox o Internet Archive). Cada subcarpeta queda como una obra y cada archivo de audio (MP3, M4A, M4B, OGG, FLAC…) como un capítulo.</p>' +
      '<textarea class="in f" id="at-url" rows="3" style="height:auto;min-height:84px" placeholder="https://…" data-autofocus></textarea>' +
      '<label class="muted" style="display:block;margin:10px 0 4px;font-size:13px">Nombre de la obra (opcional: si lo dejas vacío se usa el nombre de cada subcarpeta)</label><input class="in f" id="at-name">' +
      '<p id="at-msg" class="muted" style="min-height:22px;margin:12px 0 0"></p>' +
      '<div class="btns"><button class="btn f" data-act="atGo" data-arg="' + kind + '" id="at-go">Buscar audios y publicar</button><button class="btn ghost f" data-act="closeModal">Cerrar</button></div>');
  }
  function go(kind) {
    if (ST.busy) return;
    var urls = (document.getElementById('at-url').value || '').split(/[\s,]+/).filter(function (u) { return /^https?:\/\//.test(u); });
    var name = (document.getElementById('at-name').value || '').trim(), msg = function (t) { var e = document.getElementById('at-msg'); if (e) e.textContent = t; };
    if (!urls.length) return msg('Pega el enlace de la carpeta (empieza por https://).');
    if (!MV.cloudFiles) return msg('Actualiza la app para usar esta opción.');
    ST.busy = true; var btn = document.getElementById('at-go'); if (btn) btn.disabled = true;
    var found = [], k = 0;
    (function next() {
      var u = urls[k++];
      if (!u) return save();
      msg('Leyendo la carpeta ' + k + ' de ' + urls.length + '…');
      MV.cloudFiles(u, AUD).then(function (files) {
        (files || []).filter(function (f) { return f.url && !f.pack && AUD.test(f.file || f.title || f.url); }).forEach(function (f) {
          var path = String(f.path || '').split(' / ').filter(Boolean), serie = name || path[path.length - 1] || 'Sin título';
          found.push({ id: 'au-' + Date.now().toString(36) + '-' + found.length, tipo: kind, serie: serie.slice(0, 120), titulo: String(f.title || f.file || 'Capítulo').replace(AUD, '').slice(0, 160), archivo: String(f.file || '').slice(-80), url: f.url, at: Date.now() });
        });
      }).catch(function (e) { msg('No se pudo leer ' + u + ': ' + ((e && e.message) || '')); }).then(next);
    })();
    function save() {
      var cur = raw(), have = {}; cur.forEach(function (x) { have[x.url] = 1; });
      var add = found.filter(function (x) { return !have[x.url]; });
      if (!add.length) { ST.busy = false; if (btn) btn.disabled = false; return msg(found.length ? 'Todo lo de esa carpeta ya estaba publicado.' : 'No encontré archivos de audio en la carpeta.'); }
      msg('Publicando ' + add.length + ' capítulos…');
      var list = add.concat(cur);
      MV.acct.push({ audioExtra: list }).then(function () {
        ST.busy = false;
        if (MV.acct.pushError) return msg('No se pudo publicar: ' + MV.acct.pushError);
        if (MV.acct.config) MV.acct.config.audioExtra = list; MV.save('audioExtra', list);
        MV.closeModal(true); MV.toast(add.length + ' capítulos publicados', 4000); MV.rerender();
      }).catch(function (e) { ST.busy = false; if (btn) btn.disabled = false; msg('No se pudo publicar: ' + ((e && e.message) || '')); });
    }
  }
  function curList() { var s = raw().filter(function (x) { return x.serie === ST.serie; }); return s.sort(function (a, b) { return natural(a.titulo, b.titulo); }); }
  Object.assign(MV.ACT, {
    atPublish: function (k) { publish(k); },
    atGo: function (k) { go(k); },
    atOpen: function (n) { ST.serie = n; MV.rerender(); },
    atBack: function () { ST.serie = ''; MV.rerender(); },
    atPlay: function (i) { var l = curList(); if (!l.length || !MV.audio) return; if (MV.audio.shuffle) MV.audio.shuffle(false); MV.audio.play(l.map(track), +i || 0); },
    atDel: function (id) {
      MV.confirm('¿Quitar este capítulo?', 'Deja de verse para todos.', 'Quitar').then(function (ok) {
        if (!ok) return; var list = raw().filter(function (x) { return x.id !== id; });
        MV.acct.push({ audioExtra: list }).then(function () { if (MV.acct.config) MV.acct.config.audioExtra = list; MV.save('audioExtra', list); MV.rerender(); });
      });
    }
  });
  if (MV.on) MV.on('acct', function () { if (MV.viewName && MV.viewName() === 'podcast' && !MV.modalOpen()) MV.rerenderQuiet ? MV.rerenderQuiet() : MV.rerender(); });
})();
