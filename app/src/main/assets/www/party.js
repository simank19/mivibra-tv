/* MiVibra TV — Fiesta: ver juntos con amigos. Una sala con código (como en Movimiento y el Podcast), chat,
   sala de voz y "Ver juntos": lo que pone quien creó la sala les aparece a todos para abrirlo en el mismo minuto.
   Conexión directa entre equipos (PeerJS / WebRTC); no pasa por servidores de MiVibra ni se guarda nada. */
(function () {
  var MV = window.MV, S = MV.S, esc = MV.esc;
  var PJS = 'https://cdn.jsdelivr.net/npm/peerjs@1.5.5/dist/peerjs.min.js';
  var PF = 'mivibra-party-';
  var R = MV.party = { on: false, host: false, code: '', name: '', peer: null, conns: [], members: [], msgs: [], watch: null, mic: null, calls: [], err: '' };

  function load() {
    if (window.Peer) return Promise.resolve();
    return new Promise(function (res, rej) { var s = document.createElement('script'); s.src = PJS; s.onload = res; s.onerror = function () { rej(new Error('No se pudo cargar la conexión de la fiesta')); }; document.head.appendChild(s); });
  }
  function myName() { var p = MV.profile && MV.profile(); return (p && p.name) || (S.prefs && S.prefs.deviceName) || 'Invitado'; }
  function paint() { if (MV.viewName && MV.viewName() === 'party') { if (MV.rerenderQuiet) MV.rerenderQuiet(); else MV.rerender(); } }
  function push(m) { R.msgs.push(m); if (R.msgs.length > 120) R.msgs.shift(); paint(); }
  function send(o) { R.conns.forEach(function (c) { try { if (c.open) c.send(o); } catch (e) {} }); }
  function members() { return [{ name: R.name, host: R.host, me: true }].concat(R.conns.filter(function (c) { return c.open; }).map(function (c) { return { name: c._name || 'Invitado', host: c._host }; })); }
  function sendMembers() { if (R.host) send({ t: 'members', list: [R.name].concat(R.conns.filter(function (c) { return c.open; }).map(function (c) { return c._name || 'Invitado'; })) }); }

  function onData(c, d) {
    if (!d || typeof d !== 'object') return;
    if (d.t === 'hi') { c._name = String(d.name || 'Invitado').slice(0, 30); push({ sys: true, text: c._name + ' entró a la fiesta' }); sendMembers(); if (R.watch) c.send({ t: 'watch', w: R.watch }); if (R.mic) callOne(c.peer); return; }
    if (d.t === 'members') { R.members = d.list || []; paint(); return; }
    if (d.t === 'chat') {
      var m = { from: String(d.from || '').slice(0, 30), text: String(d.text || '').slice(0, 400) };
      push(m); if (R.host) send(Object.assign({ t: 'chat' }, m));   // quien creó la sala reparte a los demás
      if (MV.viewName() !== 'party') MV.toast('💬 ' + m.from + ': ' + m.text, 4000);
      return;
    }
    if (d.t === 'watch' && d.w) {
      R.watch = d.w; push({ sys: true, text: (d.w.by || 'Alguien') + ' puso «' + d.w.name + '»' });
      if (MV.viewName() !== 'party') MV.toast('🎬 ' + (d.w.by || 'Tu fiesta') + ' está viendo «' + d.w.name + '». Ábrelo en Fiesta para ver juntos', 6000);
      if (R.host) send({ t: 'watch', w: d.w });
      return;
    }
    if (d.t === 'bye') { c.close(); }
  }
  function wire(c) {
    R.conns.push(c);
    c.on('data', function (d) { onData(c, d); });
    c.on('open', function () { if (!R.host) c.send({ t: 'hi', name: R.name }); paint(); });
    c.on('close', function () { R.conns = R.conns.filter(function (x) { return x !== c; }); if (c._name) push({ sys: true, text: c._name + ' salió' }); if (!R.host && !R.conns.length) { R.err = 'Se cerró la sala'; leave(true); } sendMembers(); });
    c.on('error', function () {});
  }
  function start(id) {
    return load().then(function () {
      return new Promise(function (res, rej) {
        var p = id ? new window.Peer(id) : new window.Peer();
        var t = setTimeout(function () { rej(new Error('Sin conexión con el servidor de la fiesta')); }, 15000);
        p.on('open', function () { clearTimeout(t); res(p); });
        p.on('error', function (e) { clearTimeout(t); rej(e); });
      });
    });
  }
  function code() { var a = 'ABCDEFGHJKLMNPQRSTUVWXYZ23456789', s = ''; for (var i = 0; i < 5; i++) s += a[Math.floor(Math.random() * a.length)]; return s; }

  MV.partyCreate = function () {
    if (R.on) return; R.err = ''; R.name = myName(); R.code = code(); R.host = true; paint();
    return start(PF + R.code).then(function (p) {
      R.peer = p; R.on = true; R.msgs = [{ sys: true, text: 'Sala creada. Comparte el código ' + R.code + ' con tus amigos.' }];
      p.on('connection', wire); p.on('call', answer);
      p.on('disconnected', function () { try { p.reconnect(); } catch (e) {} });
      paint();
    }).catch(function (e) { R.err = /unavailable-id/.test(e && e.type) ? 'Ese código ya está en uso, intenta de nuevo' : (e && e.message) || 'No se pudo crear la sala'; R.host = false; paint(); });
  };
  MV.partyJoin = function (c) {
    c = String(c || '').toUpperCase().replace(/[^A-Z0-9]/g, '');
    if (R.on || c.length < 4) return; R.err = ''; R.name = myName(); R.code = c; R.host = false; paint();
    return start().then(function (p) {
      R.peer = p; p.on('call', answer);
      var cn = p.connect(PF + c, { reliable: true }); cn._name = 'Anfitrión'; cn._host = true; wire(cn);
      var t = setTimeout(function () { if (!cn.open) { R.err = 'No encontré la sala ' + c + '. Revisa el código.'; leave(true); } }, 12000);
      cn.on('open', function () { clearTimeout(t); R.on = true; R.msgs = [{ sys: true, text: 'Entraste a la fiesta ' + c }]; paint(); });
    }).catch(function (e) { R.err = (e && e.message) || 'No se pudo entrar'; paint(); });
  };
  function leave(quiet) {
    send({ t: 'bye' });
    micOff();
    R.conns.forEach(function (c) { try { c.close(); } catch (e) {} });
    try { R.peer && R.peer.destroy(); } catch (e) {}
    R.on = false; R.host = false; R.peer = null; R.conns = []; R.members = []; R.watch = null;
    if (!quiet) R.msgs = [];
    paint();
  }
  MV.partyLeave = function () { leave(false); };
  MV.partySay = function (text) {
    text = String(text || '').trim().slice(0, 400); if (!text || !R.on) return;
    var m = { from: R.name, text: text };
    push(m); send(Object.assign({ t: 'chat' }, m));
  };
  /** Comparte lo que se está viendo (y el minuto) con la fiesta */
  MV.partyShare = function (it, pos) {
    if (!R.on || !it || !it.key) return;
    var w = { key: it.key, name: it.name, type: it.type, pos: Math.max(0, Math.round(pos || 0)), at: Date.now(), by: R.name };
    R.watch = w; send({ t: 'watch', w: w }); push({ sys: true, text: 'Compartiste «' + it.name + '»' });
  };
  MV.partyWatch = function () {
    var w = R.watch; if (!w) return;
    var it = S.byKey[w.key];
    if (!it) { var nn = MV.norm(w.name || ''); it = (w.type === 'live' ? S.live : S.items || []).filter(function (x) { return x.type === w.type && MV.norm(x.name || '') === nn; })[0]; }
    if (!it) return MV.toast('«' + w.name + '» no está en tus listas de este equipo', 5000);
    // Mismo minuto: lo que lleva quien lo puso más el tiempo que pasó desde que lo compartió
    var pos = w.pos ? w.pos + Math.round((Date.now() - w.at) / 1000) : 0;
    if (pos > 5 && it.type !== 'live' && it.type !== 'series') {
      var pd = MV.pdata(), old = pd.progress[it.key] || {};
      pd.progress[it.key] = Object.assign({}, old, { key: it.key, name: it.name, type: it.type, pos: pos, dur: Math.max(old.dur || 0, pos + 600), ts: Date.now() });
      MV.playItem(it, true);
    } else MV.playItem(it, false);
  };

  // ---------- Sala de voz (micrófono abierto entre todos) ----------
  function audioEl(stream) { var a = new Audio(); a.autoplay = true; a.srcObject = stream; a.play().catch(function () {}); return a; }
  function answer(call) { call.answer(R.mic || undefined); call.on('stream', function (st) { call._a = audioEl(st); }); R.calls.push(call); }
  function callOne(pid) { if (!R.peer || !R.mic) return; var c = R.peer.call(pid, R.mic); if (!c) return; c.on('stream', function (st) { c._a = audioEl(st); }); R.calls.push(c); }
  function micOff() {
    if (R.mic) R.mic.getTracks().forEach(function (t) { t.stop(); });
    R.mic = null; R.calls.forEach(function (c) { try { c.close(); if (c._a) c._a.srcObject = null; } catch (e) {} }); R.calls = [];
  }
  MV.partyMic = function () {
    if (!R.on) return;
    if (R.mic) { micOff(); MV.toast('Micrófono apagado'); paint(); return; }
    if (!navigator.mediaDevices || !navigator.mediaDevices.getUserMedia) return MV.toast('Este equipo no permite usar el micrófono aquí', 5000);
    navigator.mediaDevices.getUserMedia({ audio: { echoCancellation: true, noiseSuppression: true } }).then(function (st) {
      R.mic = st; R.conns.forEach(function (c) { if (c.open) callOne(c.peer); });
      MV.toast('Micrófono encendido: todos te escuchan'); paint();
    }).catch(function () { MV.toast('No se pudo usar el micrófono (revisa el permiso)', 5000); });
  };

  // Lo que pone quien creó la sala se comparte solo
  var origPlay = MV.playItem;
  if (origPlay) MV.playItem = function (it, resume) {
    var r = origPlay.apply(this, arguments);
    try { if (R.on && R.host && it && it.type !== 'rom' && it.key) { var pg = resume && MV.progressOf(it.key); MV.partyShare(it, pg ? pg.pos : 0); } } catch (e) {}
    return r;
  };

  // ---------- Pantalla ----------
  MV.VIEWS.party = function () {
    var top = MV.topHtml ? MV.topHtml('Fiesta', '') : '<h1>Fiesta</h1>';
    if (!R.on) {
      return top + '<div class="panel glass"><h2>Ver juntos con amigos</h2><p>Crea una sala, comparte el código y vean lo mismo al tiempo, con chat y sala de voz. Lo que pongas les aparece a todos para abrirlo en el mismo minuto.</p>' +
        (R.err ? '<p style="color:#ff8a8a">' + esc(R.err) + '</p>' : '') +
        '<div class="btns"><button class="btn f" data-act="partyCreate" data-autofocus>Crear sala</button></div>' +
        '<label class="field" style="margin-top:14px">Código de la sala de un amigo<input class="in f" id="partyCode" maxlength="6" autocomplete="off" style="text-transform:uppercase;letter-spacing:.2em" placeholder="ABCDE"></label>' +
        '<div class="btns"><button class="btn ghost f" data-act="partyJoin">Entrar</button></div>' +
        '<p class="muted" style="font-size:13px">Cada uno ve con sus propias listas: lo compartido se abre si está en las listas de ese equipo.</p></div>';
    }
    var w = R.watch, mem = R.host ? members() : (R.members.length ? R.members.map(function (n) { return { name: n }; }) : members());
    return top +
      '<div class="panel glass"><div class="line"><div class="t"><b>Sala ' + esc(R.code) + (R.host ? ' · eres el anfitrión' : '') + '</b><span>' + mem.length + (mem.length === 1 ? ' persona' : ' personas') + ': ' + esc(mem.map(function (m) { return m.name; }).join(', ')) + '</span></div>' +
        '<button class="btn ghost sm f" data-act="partyMic">' + (R.mic ? '🎙 Apagar micrófono' : '🎙 Hablar') + '</button><button class="btn ghost sm f" data-act="partyLeave">Salir</button></div>' +
        (w ? '<div class="line"><div class="t"><b>🎬 ' + esc(w.name) + '</b><span>Lo puso ' + esc(w.by || '') + (w.pos ? ' · iba en el minuto ' + Math.floor((w.pos + (Date.now() - w.at) / 1000) / 60) : '') + '</span></div><button class="btn sm f" data-act="partyWatch">Ver juntos</button></div>' :
          '<p class="muted">' + (R.host ? 'Pon cualquier película, serie o canal: les aparece a todos aquí.' : 'Cuando el anfitrión ponga algo, aparece aquí para verlo juntos.') + '</p>') +
      '</div>' +
      '<div class="panel glass"><h2>Chat</h2><div class="pchat" id="pchat">' + R.msgs.map(function (m) {
        return m.sys ? '<p class="muted" style="font-size:12px;margin:4px 0">' + esc(m.text) + '</p>' : '<p style="margin:6px 0"><b>' + esc(m.from) + ':</b> ' + esc(m.text) + '</p>';
      }).join('') + '</div>' +
      '<div class="btns" style="flex-wrap:nowrap"><input class="in f" id="partyMsg" maxlength="400" autocomplete="off" placeholder="Escribe un mensaje…" style="flex:1"><button class="btn f" data-act="partySay">Enviar</button></div>' +
      '<div class="chips" style="margin-top:8px">' + ['😂', '🔥', '😱', '👏', '❤️', '¡Qué buena!'].map(function (q) { return '<button class="chip f" data-act="partyQuick" data-arg="' + esc(q) + '">' + esc(q) + '</button>'; }).join('') + '</div></div>';
  };
  MV.VIEWS.party.after = function () {
    var c = document.getElementById('pchat'); if (c) c.scrollTop = c.scrollHeight;
    var i = document.getElementById('partyMsg'); if (i) i.addEventListener('keydown', function (e) { if (e.key === 'Enter') { MV.partySay(i.value); } });
    var j = document.getElementById('partyCode'); if (j) j.addEventListener('keydown', function (e) { if (e.key === 'Enter') MV.partyJoin(j.value); });
  };
  Object.assign(MV.ACT, {
    partyCreate: function () { MV.partyCreate(); },
    partyJoin: function () { var j = document.getElementById('partyCode'); MV.partyJoin(j && j.value); },
    partyLeave: function () { MV.partyLeave(); },
    partySay: function () { var i = document.getElementById('partyMsg'); if (i) MV.partySay(i.value); },
    partyQuick: function (q) { MV.partySay(q); },
    partyMic: function () { MV.partyMic(); },
    partyWatch: function () { MV.partyWatch(); }
  });
})();
