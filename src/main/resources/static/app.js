// LiveChat client. Plain JavaScript, no build step.
// Flow: POST /api/login -> JWT -> open WebSocket (STOMP) with the JWT in the CONNECT frame
//       -> subscribe to room topics -> publish join/send/typing frames.
// SECURITY: all user text is inserted with textContent (never innerHTML), so it cannot run as HTML.
// The server enforces every permission (who may enter a private room, edit, delete, moderate);
// this page only decides which buttons to show.

(() => {
  const $ = (id) => document.getElementById(id);
  const els = {
    loginView: $('login-view'), chatView: $('chat-view'),
    loginForm: $('login-form'), username: $('username'), password: $('password'), loginError: $('login-error'),
    tabLogin: $('tab-login'), tabRegister: $('tab-register'), loginSubmit: $('login-submit'),
    passwordRule: $('password-rule'), logoutBtn: $('logout-btn'),
    me: $('me'), status: $('status'),
    notifyBtn: $('notify-btn'), rooms: $('rooms'), browse: $('browse'), roomForm: $('room-form'), roomName: $('room-name'), roomType: $('room-type'),
    leaveBtn: $('leave-btn'), membersBtn: $('members-btn'),
    online: $('online'), roomTitle: $('room-title'), roomInfo: $('room-info'),
    inviteForm: $('invite-form'), inviteName: $('invite-name'),
    messages: $('messages'), typing: $('typing'), chatError: $('chat-error'),
    messageForm: $('message-form'), messageInput: $('message-input'), sendBtn: $('send-btn'),
    sidebar: $('sidebar'), backdrop: $('backdrop'), menuBtn: $('menu-btn'),
    membersDialog: $('members-dialog'), membersTitle: $('members-title'), membersList: $('members-list'),
    membersNote: $('members-note'), membersClose: $('members-close'),
    dangerZone: $('danger-zone'), deleteForm: $('delete-form'), deleteConfirm: $('delete-confirm'),
    deleteError: $('delete-error'), builtinNote: $('builtin-note'),
  };

  const EDIT_WINDOW_MS = 15 * 60 * 1000;     // the server enforces this too; the page only hides the button
  const SESSION_KEY = 'livechat.session';
  const SESSION_GRACE_MS = 10 * 60 * 1000;   // after the last sign of life, a reopened page may still restore the login for this long
  const TOUCH_MS = 20 * 1000;                // how often an open page records "I am still here"

  const state = {
    token: null, user: null, client: null,
    room: null,            // { id, name, visibility, owner, role, admin }
    roomSubs: [],          // active subscriptions for the current room
    onlineUsers: [],       // users online in the current room
    typing: new Map(),     // user -> timeout handle, for the current room
    lastTypingSent: 0,
    ticks: new Map(),      // message id -> tick element, for MY messages in the current room
    rows: new Map(),       // message id -> { row, body, edited, actions, ticks, msg } for the current room
    lastIncomingId: 0,     // newest message from someone else that this browser has received
    seenUpTo: 0,           // newest message id we already told the server we have seen
    undo: new Map(),       // message id -> time until which I may still undo my delete
    unread: new Map(),     // channel id -> number of unread messages (sidebar badges, tab title)
    downTimer: null,       // fires when the connection has been down long enough to suspect a sleeping server
  };
  const BASE_TITLE = document.title;
  const same = (a, b) => !!a && !!b && a.toLowerCase() === b.toLowerCase();
  const roomLabel = (r) => (r.visibility === 'PRIVATE' ? '\u{1F512} ' : '# ') + r.name;

  // ---------- helpers ----------
  const setStatus = (text, cls) => { els.status.textContent = text; els.status.className = 'badge ' + (cls || ''); };
  const showError = (el, text) => { el.textContent = text || ''; el.classList.remove('ok'); };
  const showNotice = (text, ok) => { els.chatError.textContent = text || ''; els.chatError.classList.toggle('ok', !!ok); };
  const time = (iso) => new Date(iso).toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' });

  async function api(path, options = {}) {
    const headers = { 'Content-Type': 'application/json', ...(options.headers || {}) };
    if (state.token) headers.Authorization = 'Bearer ' + state.token;
    const res = await fetch(path, { ...options, headers });
    if (res.status === 401 && state.token) {
      logout('Your session has expired. Please log in again.');   // token no longer valid
    }
    if (!res.ok) {
      let detail = res.statusText;
      try { detail = (await res.json()).detail || detail; } catch (_) { /* not JSON */ }
      throw new Error(detail);
    }
    return res.status === 204 ? null : res.json();
  }

  // ---------- message ticks ----------
  // One tick = sent (saved by the server). Grey double tick = delivered (someone else's browser
  // received it). Green double tick = seen (someone else viewed it). Only YOUR messages get ticks.
  function applyTicks(el, status, seenBy) {
    const s = status || 'SENT';
    el.textContent = s === 'SENT' ? '\u2713' : '\u2713\u2713';
    el.className = 'ticks ' + s.toLowerCase();
    el.title = s === 'SEEN' ? `Seen by ${(seenBy && seenBy.length ? seenBy : ['someone']).join(', ')}`
      : s === 'DELIVERED' ? 'Delivered' : 'Sent';
    el.setAttribute('aria-label', el.title);
  }

  function setTicks(messageId, status, seenBy) {
    const el = state.ticks.get(messageId);
    if (el) applyTicks(el, status, seenBy);
  }

  const viewing = () => document.visibilityState === 'visible' && document.hasFocus();

  function sendReceipt(kind, body) {
    if (state.room && state.client && state.client.connected) {
      state.client.publish({
        destination: `/app/chat.${kind}/${state.room.id}`,
        headers: { 'content-type': 'application/json' },
        body: JSON.stringify(body),
      });
    }
  }

  /** Tell the server we have viewed everything up to the newest message we received (once per message). */
  function markSeen() {
    if (state.lastIncomingId > state.seenUpTo && viewing()) {
      state.seenUpTo = state.lastIncomingId;
      sendReceipt('seen', { upToMessageId: state.lastIncomingId });
    }
    if (state.room && viewing()) setUnread(state.room.id, 0);
  }
  window.addEventListener('focus', markSeen);
  document.addEventListener('visibilitychange', markSeen);

  // ---------- unread counts and notifications ----------
  function totalUnread() { let n = 0; state.unread.forEach((v) => { n += v; }); return n; }

  function updateTitle() {
    const n = totalUnread();
    document.title = n > 0 ? `(${n > 99 ? '99+' : n}) ${BASE_TITLE}` : BASE_TITLE;
  }

  function setUnread(roomId, n) {
    if ((state.unread.get(roomId) || 0) === n) return;
    state.unread.set(roomId, n);
    updateTitle();
    document.querySelectorAll('#rooms li[data-room-id]').forEach((li) => {
      if (Number(li.dataset.roomId) === roomId) paintBadge(li, n);
    });
  }

  function paintBadge(li, n) {
    let badge = li.querySelector('.unread');
    if (n <= 0) { if (badge) badge.remove(); return; }
    if (!badge) {
      badge = document.createElement('span');
      badge.className = 'unread';
      li.insertBefore(badge, li.querySelector('.count'));
    }
    badge.textContent = n > 99 ? '99+' : String(n);
    badge.title = n + ' unread';
  }

  /** The server says someone posted somewhere (no text is sent): count it and maybe notify. */
  function onActivity(ev) {
    if (same(ev.sender, state.user)) return;
    if (state.room && ev.roomId === state.room.id && viewing()) return;   // you are looking at it
    setUnread(ev.roomId, (state.unread.get(ev.roomId) || 0) + 1);
    if (typeof Notification !== 'undefined' && Notification.permission === 'granted') {
      const li = document.querySelector(`#rooms li[data-room-id="${ev.roomId}"]`);
      const channel = li ? li.dataset.roomName : 'a channel';
      const note = new Notification('LiveChat', { body: `New message in ${channel}`, tag: 'livechat-' + ev.roomId });
      note.onclick = () => { window.focus(); note.close(); };
    }
  }

  function syncNotifyButton() {
    els.notifyBtn.classList.toggle('hidden',
      typeof Notification === 'undefined' || Notification.permission !== 'default');
  }
  els.notifyBtn.addEventListener('click', async () => {
    try { await Notification.requestPermission(); } catch (_) { /* unsupported */ }
    syncNotifyButton();
  });
  syncNotifyButton();

  /** A message from someone else arrived live: confirm delivery, and seen too if we are looking at the page. */
  function onIncoming(msg) {
    state.lastIncomingId = Math.max(state.lastIncomingId, msg.id);
    sendReceipt('delivered', { messageIds: [msg.id] });
    markSeen();
  }

  // ---------- messages on screen ----------
  function scrollToEnd() { els.messages.scrollTop = els.messages.scrollHeight; }

  /** Simple lines that are not stored chat messages: join/leave notices and private messages. */
  function addMessage({ who, text, when, cls }) {
    const row = document.createElement('div');
    row.className = 'msg ' + (cls || '');
    if (who) {
      const w = document.createElement('span');
      w.className = 'who';
      w.textContent = who;
      row.appendChild(w);
    }
    const body = document.createElement('span');
    body.textContent = text;
    row.appendChild(body);
    if (when) {
      const t = document.createElement('span');
      t.className = 'when';
      t.textContent = time(when);
      row.appendChild(t);
    }
    els.messages.appendChild(row);
    scrollToEnd();
  }

  /** A real chat message from the server (MessageResponse): editable, deletable, with ticks on your own. */
  function addChatMessage(m) {
    const own = same(m.sender, state.user);
    const row = document.createElement('div');
    row.className = 'msg' + (own ? ' me' : '');
    row.dataset.id = m.id;

    const who = document.createElement('span');
    who.className = 'who';
    who.textContent = m.sender;
    const body = document.createElement('span');
    body.className = 'body';
    const when = document.createElement('span');
    when.className = 'when';
    when.textContent = time(m.sentAt);
    const edited = document.createElement('span');
    edited.className = 'edited hidden';
    edited.textContent = '(edited)';
    row.append(who, body, when, edited);

    let ticks = null;
    if (own) {
      ticks = document.createElement('span');
      applyTicks(ticks, m.status, m.seenBy);
      state.ticks.set(m.id, ticks);
      row.append(ticks);
    }
    const actions = document.createElement('span');
    actions.className = 'actions';
    row.append(actions);

    const entry = { row, body, edited, actions, ticks, msg: m };
    state.rows.set(m.id, entry);
    renderMessage(entry);
    els.messages.appendChild(row);
    scrollToEnd();
  }

  function renderMessage(entry) {
    const m = entry.msg;
    entry.row.classList.toggle('deleted', !!m.deleted);
    const canUndo = m.deleted && same(m.deletedBy, state.user) && (state.undo.get(m.id) || 0) > Date.now();
    if (m.deleted) {
      const mine = same(m.deletedBy, state.user);
      entry.body.textContent = !m.deletedBy || same(m.deletedBy, m.sender)
        ? (mine ? 'You deleted this message' : 'This message was deleted')
        : (mine ? `You removed ${m.sender}'s message` : `Removed by ${m.deletedBy}`);
      if (canUndo) {
        // Undo sits right next to the deleted line, like in WhatsApp.
        const undo = document.createElement('button');
        undo.type = 'button';
        undo.className = 'inline-undo';
        undo.textContent = 'Undo';
        undo.addEventListener('click', () => undoDelete(entry));
        entry.body.append(' ', undo);
      }
    } else {
      entry.body.textContent = m.text;
    }
    entry.edited.classList.toggle('hidden', !(m.edited && !m.deleted));
    if (entry.ticks) entry.ticks.classList.toggle('hidden', !!m.deleted);
    renderActions(entry);
  }

  /** Edit and delete buttons. Edit: your own message, within 15 minutes. Delete: your own, or any if you are an admin. */
  function renderActions(entry) {
    const m = entry.msg;
    entry.actions.replaceChildren();
    if (m.deleted) return;
    const own = same(m.sender, state.user);
    if (own && Date.now() - Date.parse(m.sentAt) < EDIT_WINDOW_MS) {
      entry.actions.append(actionButton('\u270E', 'Edit this message', () => startEdit(entry)));
    }
    if (own || (state.room && state.room.admin)) {
      entry.actions.append(actionButton('\u{1F5D1}', own ? 'Delete this message' : 'Delete this message (admin)',
        () => removeMessage(entry)));
    }
  }

  function actionButton(symbol, label, onClick) {
    const b = document.createElement('button');
    b.type = 'button';
    b.className = 'msg-action';
    b.textContent = symbol;
    b.title = label;
    b.setAttribute('aria-label', label);
    b.addEventListener('click', onClick);
    return b;
  }

  /** Replaces the text with an input. Enter or Save sends the change; Esc or Cancel puts the old text back. */
  function startEdit(entry) {
    const box = document.createElement('span');
    box.className = 'edit-box';
    const input = document.createElement('input');
    input.type = 'text';
    input.maxLength = 500;
    input.value = entry.msg.text;
    const save = document.createElement('button');
    save.type = 'button';
    save.textContent = 'Save';
    const cancel = document.createElement('button');
    cancel.type = 'button';
    cancel.className = 'ghost';
    cancel.textContent = 'Cancel';
    box.append(input, save, cancel);
    entry.body.replaceChildren(box);
    entry.actions.replaceChildren();
    input.focus();
    input.select();

    const finish = () => renderMessage(entry);
    const submit = async () => {
      const text = input.value.trim();
      if (!text || text === entry.msg.text) { finish(); return; }
      save.disabled = true;
      try {
        updateMessage(await api(`/api/rooms/${state.room.id}/messages/${entry.msg.id}`,
          { method: 'PATCH', body: JSON.stringify({ text }) }));
        showNotice('');
      } catch (err) {
        showNotice(err.message, false);
        finish();
      }
    };
    save.addEventListener('click', submit);
    cancel.addEventListener('click', finish);
    input.addEventListener('keydown', (e) => {
      if (e.key === 'Enter') { e.preventDefault(); submit(); }
      if (e.key === 'Escape') { e.preventDefault(); e.stopPropagation(); finish(); }
    });
  }

  // After deleting, a message can be brought back for a short while (the server allows 60 s; the toast shows 55 s).
  const UNDO_MS = 55 * 1000;

  /** After the undo window closes the row goes back to a plain "deleted" line. */
  function armUndo(roomId, messageId) {
    setTimeout(() => {
      state.undo.delete(messageId);
      const entry = state.rows.get(messageId);
      if (entry) renderMessage(entry);
    }, UNDO_MS);
  }

  async function undoDelete(entry) {
    const m = entry.msg;
    try {
      const restored = await api(`/api/rooms/${m.roomId || state.room.id}/messages/${m.id}/restore`, { method: 'POST' });
      state.undo.delete(m.id);
      updateMessage(restored);
      showNotice('');
    } catch (err) {
      state.undo.delete(m.id);
      renderMessage(entry);
      showNotice(err.message, false);
    }
  }

  async function removeMessage(entry) {
    const roomId = state.room.id;
    const messageId = entry.msg.id;
    try {
      const deleted = await api(`/api/rooms/${roomId}/messages/${messageId}`, { method: 'DELETE' });
      state.undo.set(messageId, Date.now() + UNDO_MS);   // remember it BEFORE drawing, so the row shows its Undo
      updateMessage(deleted);
      showNotice('');
      armUndo(roomId, messageId);
    } catch (err) { showNotice(err.message, false); }
  }

  /** An edit or deletion of a message that is already on screen (from the server, to everyone in the channel). */
  function updateMessage(m) {
    const entry = state.rows.get(m.id);
    if (!entry) return;
    entry.msg = { ...entry.msg, text: m.text, edited: m.edited, deleted: m.deleted, deletedBy: m.deletedBy };
    renderMessage(entry);
  }

  function clearMessages() {
    els.messages.replaceChildren();
    state.ticks.clear();
    state.rows.clear();
    state.lastIncomingId = 0;
    state.seenUpTo = 0;
  }

  function lockInput(locked) {
    els.messageInput.disabled = locked;
    els.sendBtn.disabled = locked;
  }

  // ---------- sidebar: collapsible on desktop, slide-in drawer on phones ----------
  // Phones (max 700px): the sidebar is a drawer over the chat. It starts open so you can pick a
  // channel, then closes itself when you do, when you tap the dimmed area, or when you press Esc.
  // Desktop: the sidebar is beside the chat and the ☰ button collapses it; the choice is remembered.
  const NAV_KEY = 'livechat.sidebar';
  const mobileMq = window.matchMedia('(max-width: 700px)');
  let navOpen = true;

  function applyNav() {
    const mobile = mobileMq.matches;
    els.chatView.classList.toggle('nav-open', mobile && navOpen);
    els.chatView.classList.toggle('nav-collapsed', !mobile && !navOpen);
    els.sidebar.inert = !navOpen;                       // hidden sidebar: not focusable, not read aloud
    els.menuBtn.setAttribute('aria-expanded', String(navOpen));
  }

  function setNav(open, remember) {
    navOpen = open;
    if (remember && !mobileMq.matches) {
      try { localStorage.setItem(NAV_KEY, open ? 'open' : 'closed'); } catch (_) { /* private mode */ }
    }
    applyNav();
  }

  function initNav() {
    let saved = null;
    try { saved = localStorage.getItem(NAV_KEY); } catch (_) { /* private mode */ }
    navOpen = mobileMq.matches ? true : saved !== 'closed';
    applyNav();
  }

  els.menuBtn.addEventListener('click', () => { setNav(!navOpen, true); if (navOpen) $('collapse-btn').focus(); });
  $('collapse-btn').addEventListener('click', () => { setNav(false, true); els.menuBtn.focus(); });
  els.backdrop.addEventListener('click', () => setNav(false, false));
  document.addEventListener('keydown', (e) => {
    if (e.key === 'Escape' && mobileMq.matches && navOpen && !els.membersDialog.open) setNav(false, false);
  });
  mobileMq.addEventListener('change', initNav);          // rotating the phone or resizing the window

  // ---------- login / register / logout / session ----------
  // The login is kept in localStorage so it survives a refresh AND a closed tab, but only briefly:
  // an open page records "still here" every 20 s, and a page opened later restores the login only if the
  // last record is less than 10 minutes old (otherwise it asks you to log in again). The token itself lasts
  // 2 hours and the page swaps it for a fresh one every 25 minutes. Logging out in one tab logs out the others.
  let registerMode = false;
  let refreshTimer = null;
  let touchTimer = null;

  function setMode(register) {
    registerMode = register;
    els.tabLogin.classList.toggle('active', !register);
    els.tabRegister.classList.toggle('active', register);
    els.loginSubmit.textContent = register ? 'Create account' : 'Log in';
    els.passwordRule.classList.toggle('hidden', !register);
    $('username-rule').classList.toggle('hidden', !register);
    els.tabLogin.setAttribute('aria-selected', String(!register));
    els.tabRegister.setAttribute('aria-selected', String(register));
    els.password.autocomplete = register ? 'new-password' : 'current-password';
    $('auth-title').textContent = register ? 'Create your account' : 'Welcome back';
    $('auth-sub').textContent = register
      ? 'Takes ten seconds. No email needed.' : 'Log in to jump back into your channels.';
    $('forgot-link').classList.toggle('hidden', register);
    showResetForm(false);
    showError(els.loginError, '');
    els.username.focus();
  }

  // ---------- show/hide password (eye button) ----------
  function wireEye(button) {
    const input = button.parentElement.querySelector('input');
    button.addEventListener('click', () => {
      const show = input.type === 'password';
      input.type = show ? 'text' : 'password';
      button.setAttribute('aria-pressed', String(show));
      const label = show ? 'Hide password' : 'Show password';
      button.setAttribute('aria-label', label);
      button.title = label;
      button.querySelector('.eye-on').classList.toggle('hidden', show);
      button.querySelector('.eye-off').classList.toggle('hidden', !show);
      input.focus();
    });
  }
  document.querySelectorAll('.eye').forEach(wireEye);

  // ---------- forgot password (username + recovery code + new password) ----------
  function showResetForm(show) {
    $('reset-form').classList.toggle('hidden', !show);
    els.loginForm.classList.toggle('hidden', show);
    document.querySelector('#login-view .tabs').classList.toggle('hidden', show);
    if (show) {
      $('auth-title').textContent = 'Reset your password';
      $('auth-sub').textContent = 'Use the recovery code you saved when you created your account.';
      $('reset-username').value = els.username.value;
      $('reset-username').focus();
    } else if (!registerMode) {
      $('auth-title').textContent = 'Welcome back';
      $('auth-sub').textContent = 'Log in to jump back into your channels.';
    }
    showError(els.loginError, '');
  }
  $('forgot-link').addEventListener('click', () => showResetForm(true));
  $('reset-back').addEventListener('click', () => showResetForm(false));
  $('reset-form').addEventListener('submit', async (e) => {
    e.preventDefault();
    showError(els.loginError, '');
    const button = $('reset-submit');
    button.disabled = true;
    try {
      const { recoveryCode } = await api('/api/password/reset', {
        method: 'POST',
        body: JSON.stringify({
          username: $('reset-username').value.trim(),
          recoveryCode: $('reset-code').value.trim(),
          newPassword: $('reset-password').value,
        }),
      });
      $('reset-password').value = '';
      $('reset-code').value = '';
      showRecoveryCode(recoveryCode, {
        intro: 'Your password was changed. Your old recovery code is used up: save this NEW one. It is shown only once.',
        onDone: () => { showResetForm(false); showError(els.loginError, ''); els.password.focus(); },
      });
    } catch (err) {
      showError(els.loginError, err.message);
    } finally {
      button.disabled = false;
    }
  });

  // ---------- recovery code dialog ----------
  const codeDialog = $('code-dialog');
  let codeDone = null;
  function codeStage(stage) {
    $('code-confirm').classList.toggle('hidden', stage !== 'confirm');
    $('code-show').classList.toggle('hidden', stage !== 'show');
    $('code-error').textContent = '';
  }
  /** Shows a recovery code once. The Continue button stays disabled until "I have saved it" is ticked. */
  function showRecoveryCode(code, { intro, onDone } = {}) {
    $('code-value').textContent = code;
    $('code-intro').textContent = intro
      || 'Save this code somewhere safe (a password manager or paper). It is the only way to reset your password if you forget it, and it is shown only once.';
    $('code-saved').checked = false;
    $('code-done').disabled = true;
    $('code-copy').textContent = 'Copy';
    codeDone = onDone || null;
    codeStage('show');
    if (!codeDialog.open) codeDialog.showModal();
  }
  $('code-saved').addEventListener('change', (e) => { $('code-done').disabled = !e.target.checked; });
  $('code-copy').addEventListener('click', async () => {
    try { await navigator.clipboard.writeText($('code-value').textContent); $('code-copy').textContent = 'Copied'; }
    catch (_) { $('code-copy').textContent = 'Select and copy it by hand'; }
  });
  codeDialog.addEventListener('cancel', (e) => { if (!$('code-show').classList.contains('hidden')) e.preventDefault(); });   // Esc must not skip saving the code
  $('code-done').addEventListener('click', () => {
    $('code-value').textContent = '';
    codeDialog.close();
    const next = codeDone; codeDone = null;
    if (next) next();
  });
  $('code-cancel').addEventListener('click', () => { $('code-password').value = ''; codeDialog.close(); });
  $('recovery-btn').addEventListener('click', () => {
    $('code-password').value = '';
    codeStage('confirm');
    codeDialog.showModal();
    $('code-password').focus();
  });
  $('code-confirm').addEventListener('submit', async (e) => {
    e.preventDefault();
    try {
      const { recoveryCode } = await api('/api/account/recovery-code', {
        method: 'POST', body: JSON.stringify({ password: $('code-password').value }),
      });
      $('code-password').value = '';
      showRecoveryCode(recoveryCode, { intro: 'This is your new recovery code. Any older code no longer works. It is shown only once.' });
    } catch (err) { $('code-error').textContent = err.message; }
  });
  els.tabLogin.addEventListener('click', () => setMode(false));
  els.tabRegister.addEventListener('click', () => setMode(true));

  function readSession() {
    try { return JSON.parse(localStorage.getItem(SESSION_KEY) || 'null'); } catch (_) { return null; }
  }

  /** Stores the login together with "I was here just now". */
  function saveSession() {
    try {
      localStorage.setItem(SESSION_KEY, JSON.stringify({ token: state.token, user: state.user, lastSeen: Date.now() }));
    } catch (_) { /* private mode: the login simply will not survive a refresh */ }
  }

  /** Records that this page is still open, without touching the token. */
  function touchSession() {
    if (!state.token) return;
    const saved = readSession();
    if (saved && saved.token) {
      try { localStorage.setItem(SESSION_KEY, JSON.stringify({ ...saved, lastSeen: Date.now() })); } catch (_) { /* ignore */ }
    }
  }

  function clearSession() {
    try { localStorage.removeItem(SESSION_KEY); } catch (_) { /* private mode */ }
  }

  // Keep the "still here" record fresh while the page is open, and stamp it again as the page is left or shown.
  window.addEventListener('pagehide', touchSession);
  document.addEventListener('visibilitychange', touchSession);

  // Another tab logged out (or refreshed the token): follow it.
  window.addEventListener('storage', (e) => {
    if (e.key !== SESSION_KEY || !state.token) return;
    if (!e.newValue) {
      logout('You logged out in another tab.');
    } else {
      try {
        const other = JSON.parse(e.newValue);
        if (other && other.token && same(other.user, state.user)) state.token = other.token;   // use the freshest token
      } catch (_) { /* ignore */ }
    }
  });

  // ---------- change password, and the site-admin reset tool ----------
  const pwDialog = $('pw-dialog');
  const adminDialog = $('admin-dialog');
  $('change-pw-btn').addEventListener('click', () => { $('pw-form').reset(); $('pw-msg').textContent = ''; pwDialog.showModal(); });
  $('pw-cancel').addEventListener('click', () => { $('pw-form').reset(); pwDialog.close(); });
  $('pw-form').addEventListener('submit', async (e) => {
    e.preventDefault();
    try {
      await api('/api/account/password', { method: 'POST',
        body: JSON.stringify({ currentPassword: $('pw-current').value, newPassword: $('pw-new').value }) });
      $('pw-form').reset();
      pwDialog.close();
      showNotice('Password changed.', true);
    } catch (err) { $('pw-msg').textContent = err.message; }
  });
  $('admin-reset-btn').addEventListener('click', () => {
    $('admin-form').reset(); $('admin-msg').textContent = '';
    $('admin-result').classList.add('hidden'); $('admin-temp').textContent = '';
    adminDialog.showModal();
  });
  $('admin-cancel').addEventListener('click', () => { $('admin-temp').textContent = ''; adminDialog.close(); });
  $('admin-form').addEventListener('submit', async (e) => {
    e.preventDefault();
    $('admin-msg').textContent = '';
    $('admin-result').classList.add('hidden'); $('admin-temp').textContent = '';
    try {
      const { temporaryPassword } = await api('/api/admin/reset-password', { method: 'POST',
        body: JSON.stringify({ username: $('admin-user').value.trim() }) });
      $('admin-temp').textContent = temporaryPassword;
      $('admin-result').classList.remove('hidden');
    } catch (err) { $('admin-msg').textContent = err.message; }
  });
  async function showAdminToolsIfAllowed() {
    $('admin-reset-btn').classList.add('hidden');
    try {
      const me = await api('/api/me');
      $('admin-reset-btn').classList.toggle('hidden', !me.siteAdmin);   // the server checks again on every use
    } catch (_) { /* not critical */ }
  }

  function startSession(token, username) {
    state.token = token;
    state.user = username;
    saveSession();
    els.me.textContent = username;
    $('account-avatar').textContent = username.charAt(0).toUpperCase();
    els.loginView.classList.add('hidden');
    els.chatView.classList.remove('hidden');
    initNav();
    connect();
    loadRooms();
    showAdminToolsIfAllowed();
    clearInterval(refreshTimer);
    refreshTimer = setInterval(refreshToken, 25 * 60 * 1000);
    clearInterval(touchTimer);
    touchTimer = setInterval(touchSession, TOUCH_MS);
  }

  async function refreshToken() {
    if (!state.token) return;
    try {
      const res = await fetch('/api/session/refresh', { method: 'POST', headers: { Authorization: 'Bearer ' + state.token } });
      if (res.status === 401) { logout('Your session has expired. Please log in again.'); return; }
      if (res.ok) {
        const data = await res.json();
        state.token = data.token;
        saveSession();
      }
    } catch (_) { /* offline for a moment: try again next time */ }
  }

  /** On page load: if this tab had a session, swap its token for a fresh one and go straight back into the chat. */
  async function restoreSession() {
    const saved = readSession();
    if (!saved || !saved.token) return;
    if (!saved.lastSeen || Date.now() - saved.lastSeen > SESSION_GRACE_MS) {
      clearSession();                                  // away for more than 10 minutes: log in again
      return;
    }
    els.loginView.classList.add('hidden');            // avoid flashing the login form while we check
    try {
      const res = await fetch('/api/session/refresh', { method: 'POST', headers: { Authorization: 'Bearer ' + saved.token } });
      if (res.ok) {
        const data = await res.json();
        startSession(data.token, data.username);
        return;
      }
      clearSession();
    } catch (_) { /* server unreachable: fall through to the login form */ }
    els.loginView.classList.remove('hidden');
  }

  /** Back to the login screen: close the connection and forget everything about the session. */
  function logout(message) {
    clearInterval(refreshTimer);
    clearInterval(touchTimer);
    clearSession();
    if (state.client) { state.client.deactivate(); state.client = null; }
    state.token = null; state.user = null; state.room = null; state.roomSubs = [];
    state.onlineUsers = [];
    clearMessages();
    clearAllTyping();
    els.rooms.replaceChildren();
    els.online.replaceChildren();
    els.roomTitle.textContent = 'Pick a channel';
    els.roomInfo.textContent = '';
    updateHeaderControls();
    if (els.membersDialog.open) els.membersDialog.close();
    lockInput(true);
    showNotice('');
    setStatus('offline', '');
    els.password.value = '';
    els.chatView.classList.add('hidden');
    els.loginView.classList.remove('hidden');
    showError(els.loginError, message || '');
  }
  els.logoutBtn.addEventListener('click', () => { closeAccountMenu(); logout(''); });

  // ---------- account menu (bottom of the sidebar) ----------
  const accountMenu = $('account-menu');
  const accountBtn = $('account-btn');
  function closeAccountMenu() {
    accountMenu.classList.add('hidden');
    accountBtn.setAttribute('aria-expanded', 'false');
  }
  accountBtn.addEventListener('click', (e) => {
    e.stopPropagation();
    const open = accountMenu.classList.toggle('hidden') === false;
    accountBtn.setAttribute('aria-expanded', String(open));
    if (open) accountMenu.querySelector('button:not(.hidden)').focus();
  });
  accountMenu.addEventListener('click', (e) => { if (e.target.closest('button')) closeAccountMenu(); });
  document.addEventListener('click', (e) => { if (!e.target.closest('.account-bar')) closeAccountMenu(); });
  document.addEventListener('keydown', (e) => {
    if (e.key === 'Escape' && !accountMenu.classList.contains('hidden')) { closeAccountMenu(); accountBtn.focus(); }
  });

  els.loginForm.addEventListener('submit', async (e) => {
    e.preventDefault();
    showError(els.loginError, '');
    els.loginSubmit.disabled = true;
    try {
      const { token, username, recoveryCode } = await api(registerMode ? '/api/register' : '/api/login', {
        method: 'POST',
        body: JSON.stringify({ username: els.username.value.trim(), password: els.password.value }),
      });
      els.password.value = '';   // do not keep the password in the page
      if (recoveryCode) {
        // New account: make sure the person sees the recovery code before the chat opens.
        showRecoveryCode(recoveryCode, { onDone: () => startSession(token, username) });
      } else {
        startSession(token, username);
      }
    } catch (err) {
      showError(els.loginError, err.message);
    } finally {
      els.loginSubmit.disabled = false;
    }
  });

  // ---------- websocket / STOMP ----------
  function connect() {
    const scheme = location.protocol === 'https:' ? 'wss' : 'ws';
    setStatus('connecting', 'connecting');
    const client = new StompJs.Client({
      brokerURL: `${scheme}://${location.host}/ws`,
      // Read the token again on every (re)connect, because it is replaced every 25 minutes.
      beforeConnect: (c) => { c.connectHeaders = { Authorization: 'Bearer ' + state.token }; },
      reconnectDelay: 3000,            // auto-reconnect
      heartbeatIncoming: 10000,
      heartbeatOutgoing: 10000,
    });

    client.onConnect = () => {
      clearTimeout(state.downTimer);
      state.downTimer = null;
      state.waking = false;
      setStatus('online', 'online');
      showNotice('');
      // Private per-user destinations
      client.subscribe('/user/queue/errors', (m) => showNotice(JSON.parse(m.body).message, false));
      client.subscribe('/user/queue/private', (m) => {
        const p = JSON.parse(m.body);
        addMessage({
          who: same(p.from, state.user) ? `(private to ${p.to})` : `(private from ${p.from})`,
          text: p.text, when: p.sentAt, cls: 'private',
        });
      });
      // Ticks for my own messages: the server tells me when someone received or viewed them.
      client.subscribe('/user/queue/receipts', (m) => {
        const ev = JSON.parse(m.body);
        if (state.room && ev.roomId === state.room.id) {
          ev.updates.forEach((u) => setTicks(u.messageId, u.status, u.seenBy));
        }
      });
      client.subscribe('/user/queue/activity', (m) => onActivity(JSON.parse(m.body)));
      // Room list updates: a new public room, a deleted channel, or an invitation to a private one.
      client.subscribe('/topic/rooms', (m) => onRoomEvent(JSON.parse(m.body)));
      client.subscribe('/user/queue/rooms', (m) => onRoomEvent(JSON.parse(m.body)));
      // After a reconnect the server forgot our rooms, so re-join the current one.
      if (state.room) enterRoom(state.room, { keepMessages: true });
    };
    client.onWebSocketClose = () => {
      setStatus(state.waking ? 'waking up...' : 'reconnecting...', 'connecting');
      // The free host sleeps when idle and takes up to a minute to wake: explain instead of looking broken.
      if (!state.downTimer) {
        state.downTimer = setTimeout(() => {
          if (!client.connected) {
            state.waking = true;
            setStatus('waking up...', 'connecting');
            showNotice('The free server may be waking up. This can take up to a minute. Reconnecting automatically...', false);
          }
        }, 10000);
      }
    };
    client.onStompError = (frame) => {
      const msg = frame.headers.message || 'Connection rejected';
      showNotice(msg, false);
      if (/UNAUTHORIZED|TOO_MANY_SESSIONS/.test(msg)) {
        logout(msg.replace(/^[A-Z_]+:\s*/, ''));   // do not keep retrying a rejected login
      } else {
        // e.g. the server refused a room subscription. The server closes the connection after an
        // ERROR frame, so forget the room; otherwise the auto-reconnect would try it again forever.
        clearRoomUi();
        loadRooms();
      }
    };
    client.activate();
    state.client = client;
  }

  /** Messages on /topic/rooms and /user/queue/rooms: a channel was created, you were invited, or one was deleted. */
  function onRoomEvent(ev) {
    if (ev.type === 'DELETED') {
      if (state.room && state.room.id === ev.roomId) {
        clearRoomUi();
        showNotice(`"${ev.name}" was deleted by ${ev.by}`, false);
      }
      loadRooms();
      return;
    }
    if (ev.type === 'REMOVED') {
      if (state.room && state.room.id === ev.roomId) {
        clearRoomUi();
      }
      showNotice(`You were removed from "${ev.name}" by ${ev.by}`, false);
      loadRooms();
      return;
    }
    loadRooms();
    if (ev.visibility === 'PRIVATE' && ev.member && !same(ev.owner, state.user) && ev.role !== 'OWNER') {
      showNotice(`You were invited to the private room "${ev.name}"`, true);
    }
  }

  // ---------- rooms ----------
  async function loadRooms() {
    try {
      renderRooms(await api('/api/rooms'));
    } catch (err) { showNotice(err.message, false); }
  }

  // The sidebar shows the channels you have joined; the dropdown lists public ones you have not.
  function renderRooms(allRooms) {
    const rooms = allRooms.filter((r) => r.member);
    els.rooms.replaceChildren();
    if (rooms.length === 0) {
      const empty = document.createElement('li');
      empty.className = 'muted small';
      empty.textContent = 'No channels yet. Browse or create one.';
      els.rooms.appendChild(empty);
    }
    // Two groups, each with its own heading: public channels, then private ones (hidden when empty).
    const groups = [
      { title: 'Public channels', items: rooms.filter((r) => r.visibility !== 'PRIVATE') },
      { title: 'Private channels', items: rooms.filter((r) => r.visibility === 'PRIVATE') },
    ];
    groups.filter((g) => g.items.length > 0).forEach((group) => {
      const heading = document.createElement('li');
      heading.className = 'group-title';
      heading.textContent = `${group.title} (${group.items.length})`;
      els.rooms.appendChild(heading);
      group.items.forEach(renderRoomItem);
    });
    function renderRoomItem(room) {
      const li = document.createElement('li');
      li.dataset.roomId = room.id;
      li.dataset.roomName = roomLabel(room);
      if (state.room && state.room.id === room.id) li.classList.add('active');
      const name = document.createElement('span');
      name.textContent = roomLabel(room);
      const count = document.createElement('span');
      count.className = 'count';
      count.textContent = room.online;
      count.title = room.online + ' online';
      li.append(name, count);
      const openAndViewed = state.room && state.room.id === room.id && viewing();
      state.unread.set(room.id, openAndViewed ? 0 : (room.unread || 0));
      paintBadge(li, state.unread.get(room.id));
      li.addEventListener('click', () => enterRoom(room));
      els.rooms.appendChild(li);
    }
    renderBrowse(allRooms);
    updateTitle();
    // Keep the open channel's permissions current (you may have just been promoted or demoted).
    if (state.room) {
      const current = allRooms.find((r) => r.id === state.room.id);
      if (current) applyRoomFlags(current);
    }
  }

  function renderBrowse(allRooms) {
    const available = allRooms.filter((r) => r.visibility === 'PUBLIC' && !r.member);
    els.browse.replaceChildren();
    const placeholder = document.createElement('option');
    placeholder.value = '';
    placeholder.textContent = available.length
      ? `Browse public channels (${available.length})...` : 'No other public channels';
    els.browse.appendChild(placeholder);
    available.forEach((room) => {
      const opt = document.createElement('option');
      opt.value = room.id;
      opt.textContent = `# ${room.name}  (${room.online} online)`;
      els.browse.appendChild(opt);
    });
    els.browse.disabled = available.length === 0;
  }

  /** Buttons in the channel header depend on the channel and on what you may do in it. */
  function updateHeaderControls() {
    const r = state.room;
    els.membersBtn.classList.toggle('hidden', !r);
    els.inviteForm.classList.toggle('hidden', !(r && r.visibility === 'PRIVATE' && r.admin));
    els.leaveBtn.classList.toggle('hidden', !(r && r.role && r.role !== 'OWNER'));   // owners delete instead
  }

  function applyRoomFlags(room) {
    const wasAdmin = state.room.admin;
    Object.assign(state.room, { name: room.name, visibility: room.visibility, owner: room.owner, role: room.role, admin: room.admin });
    updateHeaderControls();
    if (wasAdmin !== room.admin) state.rows.forEach(renderActions);   // delete buttons on other people's messages
  }

  /** Leaves the open channel on screen without any server call (after leaving, being removed, or it being deleted). */
  function clearRoomUi() {
    leaveCurrentRoom(null);            // tells the room we left and drops its subscriptions
    state.room = null;
    lockInput(true);
    clearMessages();
    els.roomTitle.textContent = 'Pick a channel';
    els.roomInfo.textContent = '';
    renderOnline([]);
    updateHeaderControls();
    if (els.membersDialog.open) els.membersDialog.close();
  }

  // Picking a channel from the dropdown joins it, adds it to the sidebar and opens it.
  els.browse.addEventListener('change', async () => {
    const id = els.browse.value;
    if (!id) return;
    try {
      const joined = await api(`/api/rooms/${id}/join`, { method: 'POST' });
      await loadRooms();
      enterRoom(joined);
    } catch (err) { showNotice(err.message, false); }
    els.browse.value = '';
  });

  els.leaveBtn.addEventListener('click', async () => {
    const room = state.room;
    if (!room || !room.role || room.role === 'OWNER') return;
    if (room.visibility === 'PRIVATE'
        && !window.confirm(`Leave "${room.name}"? You will need a new invitation to come back.`)) return;
    try {
      await api(`/api/rooms/${room.id}/membership`, { method: 'DELETE' });
      clearRoomUi();
      showNotice(room.visibility === 'PRIVATE'
        ? `You left "${room.name}".` : `You left "${room.name}". You can rejoin it from the Browse list.`, true);
      loadRooms();
    } catch (err) { showNotice(err.message, false); }
  });

  els.roomForm.addEventListener('submit', async (e) => {
    e.preventDefault();
    const name = els.roomName.value.trim();
    if (!name) return;
    try {
      const created = await api('/api/rooms', {
        method: 'POST',
        body: JSON.stringify({ name, visibility: els.roomType.value }),
      });
      els.roomName.value = '';
      els.roomType.value = 'PUBLIC';
      await loadRooms();
      await enterRoom(created);
      showNotice(`${created.visibility === 'PRIVATE' ? 'Private' : 'Public'} channel "${created.name}" created`, true);
    } catch (err) { showNotice(err.message, false); }
  });

  // ---------- invite box: suggestions as you type ----------
  const suggestBox = $('invite-suggest');
  let suggestItems = [];
  let suggestIndex = -1;
  let suggestTimer = null;
  let suggestSeq = 0;

  function closeSuggest() {
    suggestBox.classList.add('hidden');
    suggestBox.replaceChildren();
    els.inviteName.setAttribute('aria-expanded', 'false');
    suggestItems = []; suggestIndex = -1;
  }

  function infoRow(text) {
    const li = document.createElement('li');
    li.className = 'info';
    li.textContent = text;
    return li;
  }

  function paintSuggest(typed, names) {
    suggestBox.replaceChildren();
    suggestItems = names;
    suggestIndex = -1;
    if (names.length === 0) {
      suggestBox.append(infoRow(`No one to invite matches "${typed}". They may not exist, or are already in this channel.`));
    }
    names.forEach((name, i) => {
      const li = document.createElement('li');
      li.setAttribute('role', 'option');
      const avatar = document.createElement('span');
      avatar.className = 'avatar';
      avatar.textContent = name.charAt(0).toUpperCase();
      const label = document.createElement('span');
      const head = document.createElement('b');
      head.textContent = name.slice(0, typed.length);   // the part you typed, highlighted
      label.append(head, document.createTextNode(name.slice(typed.length)));
      li.append(avatar, label);
      li.addEventListener('mousedown', (e) => { e.preventDefault(); pickSuggestion(i); });   // before the input loses focus
      suggestBox.appendChild(li);
    });
    suggestBox.classList.remove('hidden');
    els.inviteName.setAttribute('aria-expanded', 'true');
  }

  function pickSuggestion(i) {
    els.inviteName.value = suggestItems[i];
    closeSuggest();
    els.inviteName.focus();
  }

  async function fetchSuggestions() {
    const typed = els.inviteName.value.trim();
    if (!typed || !state.room) { closeSuggest(); return; }
    const mine = ++suggestSeq;   // ignore answers that arrive after you typed something newer
    try {
      const names = await api(`/api/rooms/${state.room.id}/user-suggestions?q=${encodeURIComponent(typed)}`);
      if (mine === suggestSeq && els.inviteName.value.trim() === typed) paintSuggest(typed, names);
    } catch (_) { closeSuggest(); }
  }

  els.inviteName.addEventListener('input', () => {
    showNotice('');
    clearTimeout(suggestTimer);
    suggestTimer = setTimeout(fetchSuggestions, 180);
  });
  els.inviteName.addEventListener('keydown', (e) => {
    if (suggestBox.classList.contains('hidden') || suggestItems.length === 0) return;
    const rows = [...suggestBox.querySelectorAll('li[role=option]')];
    if (e.key === 'ArrowDown' || e.key === 'ArrowUp') {
      e.preventDefault();
      suggestIndex = (suggestIndex + (e.key === 'ArrowDown' ? 1 : -1) + rows.length) % rows.length;
      rows.forEach((r, i) => r.classList.toggle('active', i === suggestIndex));
    } else if (e.key === 'Enter' && suggestIndex >= 0) {
      e.preventDefault();
      pickSuggestion(suggestIndex);
    } else if (e.key === 'Escape') {
      closeSuggest();
    }
  });
  els.inviteName.addEventListener('blur', () => setTimeout(closeSuggest, 120));

  /** Turns the server's answer into what a person expects to read. */
  function inviteMessage(err, name) {
    if (/No registered user/i.test(err.message)) return `No user named "${name}" exists. Check the spelling.`;
    return err.message;
  }

  els.inviteForm.addEventListener('submit', async (e) => {
    e.preventDefault();
    const name = els.inviteName.value.trim();
    if (!name || !state.room) return;
    closeSuggest();
    try {
      const before = await api(`/api/rooms/${state.room.id}/members`);
      if (before.some((m) => same(m.username, name))) { showNotice(`${name} is already in this channel.`, false); return; }
      await api(`/api/rooms/${state.room.id}/members`, { method: 'POST', body: JSON.stringify({ username: name }) });
      els.inviteName.value = '';
      showNotice(`Invited ${name}. They will see the channel in their list.`, true);
      refreshRoomInfo();
    } catch (err) { showNotice(inviteMessage(err, name), false); }
  });

  async function refreshRoomInfo() {
    const room = state.room;
    els.roomInfo.textContent = '';
    if (!room || room.visibility !== 'PRIVATE') return;
    try {
      const members = await api(`/api/rooms/${room.id}/members`);
      if (state.room && state.room.id === room.id) {
        els.roomInfo.textContent = `Private channel \u00B7 ${members.length} member${members.length === 1 ? '' : 's'}`;
      }
    } catch (_) { /* not critical */ }
  }

  function leaveCurrentRoom(nextRoomId) {
    if (state.room && state.room.id !== nextRoomId && state.client && state.client.connected) {
      state.client.publish({ destination: `/app/room.leave/${state.room.id}` });
    }
    state.roomSubs.forEach((s) => { try { s.unsubscribe(); } catch (_) { /* connection already gone */ } });
    state.roomSubs = [];
    clearAllTyping();
  }

  async function enterRoom(room, { keepMessages = false } = {}) {
    if (!state.client || !state.client.connected) return;

    let history = [];
    if (!keepMessages) {
      // Ask for the history FIRST. For a private room we are not in, this fails with "not found"
      // and we stop before subscribing to anything.
      try {
        history = await api(`/api/rooms/${room.id}/messages`);
      } catch (err) {
        showNotice(err.message, false);
        loadRooms();
        return;
      }
    }

    leaveCurrentRoom(room.id);
    state.room = { id: room.id, name: room.name, visibility: room.visibility, owner: room.owner,
      role: room.role, admin: !!room.admin };
    els.roomTitle.textContent = roomLabel(room);
    updateHeaderControls();
    lockInput(false);
    if (!mobileMq.matches) els.messageInput.focus();   // on a phone, focusing would pop up the keyboard
    if (!keepMessages && mobileMq.matches) setNav(false, false);   // picked a channel: close the drawer
    showNotice('');
    refreshRoomInfo();
    renderOnline([]);

    if (!keepMessages) {
      clearMessages();
      history.forEach((m) => {
        if (!same(m.sender, state.user)) state.lastIncomingId = Math.max(state.lastIncomingId, m.id);   // reading history = seeing it
        addChatMessage(m);
      });
    }

    // Subscribe BEFORE joining so we do not miss our own join/presence event.
    const c = state.client;
    state.roomSubs.push(
      c.subscribe(`/topic/room.${room.id}.messages`, (m) => {
        const msg = JSON.parse(m.body);
        if (state.rows.has(msg.id)) { updateMessage(msg); return; }   // an edit or deletion of a message already shown
        if (msg.edited || msg.deleted) return;                        // ...of one we never loaded (older history)
        addChatMessage(msg);
        if (!same(msg.sender, state.user)) onIncoming(msg);   // confirm delivery (and "seen" if the page is in view)
        stopTyping(msg.sender);                               // a sent message ends that person's "typing"
      }),
      c.subscribe(`/topic/room.${room.id}.presence`, (m) => {
        const ev = JSON.parse(m.body);
        renderOnline(ev.onlineUsers);
        if (ev.type === 'LEFT') stopTyping(ev.user);
        // The server has now processed MY join, so it will accept my "seen" for what I just loaded.
        if (ev.type === 'JOINED' && same(ev.user, state.user)) { state.seenUpTo = 0; markSeen(); }
        if (!same(ev.user, state.user)) {
          addMessage({ text: `${ev.user} ${ev.type === 'JOINED' ? 'joined' : 'left'}`, cls: 'system' });
        }
        loadRooms();   // refresh the online counts
      }),
      c.subscribe(`/topic/room.${room.id}.typing`, (m) => {
        const ev = JSON.parse(m.body);
        if (!same(ev.user, state.user)) showTyping(ev.user);
      }),
      c.subscribe(`/topic/room.${room.id}.roles`, (m) => onRoleEvent(JSON.parse(m.body))),
    );
    c.publish({ destination: `/app/room.join/${room.id}` });
    loadRooms();
  }

  function renderOnline(users) {
    state.onlineUsers = users;
    els.online.replaceChildren();
    users.forEach((u) => {
      const li = document.createElement('li');
      const dot = document.createElement('span');
      dot.className = 'dot';
      dot.textContent = '\u25CF';
      const name = document.createElement('span');
      name.textContent = u + (same(u, state.user) ? ' (you)' : '');
      li.append(dot, name);
      if (state.typing.has(u)) {
        const tag = document.createElement('span');
        tag.className = 'tag';
        tag.textContent = 'typing...';
        li.append(tag);
      }
      if (!same(u, state.user)) {
        li.title = 'Send a private message';
        li.addEventListener('click', () => {
          els.messageInput.value = `/w ${u} `;
          if (mobileMq.matches) setNav(false, false);   // drawer closes so you can type the message
          els.messageInput.focus();
        });
      }
      els.online.appendChild(li);
    });
  }

  // ---------- members, admins and deleting a channel ----------
  async function onRoleEvent(ev) {
    await loadRooms();                       // refreshes my own permissions in this channel
    if (same(ev.username, state.user)) {
      showNotice(ev.role === 'MEMBER' ? 'You are no longer an admin of this channel'
        : 'You are now an admin of this channel', ev.role !== 'MEMBER');
    }
    if (els.membersDialog.open) renderMembers();
  }

  els.membersBtn.addEventListener('click', async () => {
    if (!state.room) return;
    els.membersTitle.textContent = `Members of ${roomLabel(state.room)}`;
    showError(els.membersNote, '');
    showError(els.deleteError, '');
    els.deleteConfirm.value = '';
    // Built-in channels have no owner and can never be deleted.
    els.dangerZone.classList.toggle('hidden', !(state.room.admin && state.room.owner));
    els.builtinNote.classList.toggle('hidden', !!state.room.owner);
    els.membersDialog.showModal();
    await renderMembers();
  });
  els.membersClose.addEventListener('click', () => els.membersDialog.close());
  els.membersDialog.addEventListener('click', (e) => { if (e.target === els.membersDialog) els.membersDialog.close(); });

  async function renderMembers() {
    const room = state.room;
    if (!room) return;
    let members;
    try {
      members = await api(`/api/rooms/${room.id}/members`);
    } catch (err) { showError(els.membersNote, err.message); return; }
    els.membersList.replaceChildren();
    members.forEach((m) => {
      const li = document.createElement('li');
      const name = document.createElement('span');
      name.className = 'name';
      name.textContent = m.username + (same(m.username, state.user) ? ' (you)' : '');
      const badge = document.createElement('span');
      badge.className = 'role-badge ' + m.role.toLowerCase();
      badge.textContent = m.role === 'OWNER' ? 'Owner' : m.role === 'ADMIN' ? 'Admin' : 'Member';
      li.append(name, badge);
      if (room.admin && m.role !== 'OWNER' && !same(m.username, state.user)) {
        const btn = document.createElement('button');
        btn.type = 'button';
        btn.className = 'ghost';
        btn.textContent = m.role === 'ADMIN' ? 'Remove admin' : 'Make admin';
        btn.addEventListener('click', () => changeRole(m.username, m.role !== 'ADMIN'));
        const kick = document.createElement('button');
        kick.type = 'button';
        kick.className = 'danger-btn';
        kick.textContent = 'Remove';
        kick.title = `Remove ${m.username} from this channel`;
        kick.addEventListener('click', () => removeMember(m.username));
        li.append(btn, kick);
      }
      els.membersList.appendChild(li);
    });
  }

  async function removeMember(username) {
    const where = state.room.visibility === 'PRIVATE' ? 'They will need a new invitation to come back.' : 'They can join again later.';
    if (!window.confirm(`Remove ${username} from this channel? ${where}`)) return;
    showError(els.membersNote, '');
    try {
      await api(`/api/rooms/${state.room.id}/members/${encodeURIComponent(username)}`, { method: 'DELETE' });
      await renderMembers();
      refreshRoomInfo();
    } catch (err) { showError(els.membersNote, err.message); }
  }

  async function changeRole(username, makeAdmin) {
    showError(els.membersNote, '');
    try {
      if (makeAdmin) {
        await api(`/api/rooms/${state.room.id}/admins`, { method: 'POST', body: JSON.stringify({ username }) });
      } else {
        await api(`/api/rooms/${state.room.id}/admins/${encodeURIComponent(username)}`, { method: 'DELETE' });
      }
      await renderMembers();
    } catch (err) { showError(els.membersNote, err.message); }
  }

  els.deleteForm.addEventListener('submit', async (e) => {
    e.preventDefault();
    const room = state.room;
    if (!room) return;
    showError(els.deleteError, '');
    try {
      await api(`/api/rooms/${room.id}?confirmName=${encodeURIComponent(els.deleteConfirm.value.trim())}`, { method: 'DELETE' });
      clearRoomUi();                       // also closes the dialog
      showNotice(`Channel "${room.name}" was deleted`, true);
      loadRooms();
    } catch (err) { showError(els.deleteError, err.message); }
  });

  // ---------- typing indicator ----------
  // Everyone in the room sees who is typing: "A is typing", "A and B are typing",
  // "A, B and C are typing", "A, B and 2 others are typing". Each entry expires after 3 s.
  function typingText() {
    const names = [...state.typing.keys()];
    if (names.length === 0) return null;
    if (names.length === 1) return `${names[0]} is typing`;
    if (names.length === 2) return `${names[0]} and ${names[1]} are typing`;
    if (names.length === 3) return `${names[0]}, ${names[1]} and ${names[2]} are typing`;
    return `${names[0]}, ${names[1]} and ${names.length - 2} others are typing`;
  }

  function renderTyping() {
    els.typing.replaceChildren();
    const text = typingText();
    if (text) {
      els.typing.append(document.createTextNode(text));
      const dots = document.createElement('span');
      dots.className = 'typing-dots';
      dots.innerHTML = '<span>.</span><span>.</span><span>.</span>';   // static markup only, no user text
      els.typing.append(dots);
    }
    renderOnline(state.onlineUsers);   // also tags the person in the online list
  }

  function showTyping(user) {
    clearTimeout(state.typing.get(user));
    state.typing.set(user, setTimeout(() => stopTyping(user), 3000));
    renderTyping();
  }

  function stopTyping(user) {
    if (state.typing.has(user)) {
      clearTimeout(state.typing.get(user));
      state.typing.delete(user);
      renderTyping();
    }
  }

  function clearAllTyping() {
    state.typing.forEach((handle) => clearTimeout(handle));
    state.typing.clear();
    els.typing.replaceChildren();
  }

  els.messageInput.addEventListener('input', () => {
    // throttle: at most one typing event every 2 seconds; never for private messages
    const now = Date.now();
    if (state.room && state.client && state.client.connected && now - state.lastTypingSent > 2000
        && els.messageInput.value.trim() !== '' && !els.messageInput.value.startsWith('/w ')) {
      state.lastTypingSent = now;
      state.client.publish({ destination: `/app/chat.typing/${state.room.id}` });
    }
  });

  // ---------- sending ----------
  els.messageForm.addEventListener('submit', (e) => {
    e.preventDefault();
    const text = els.messageInput.value.trim();
    if (!text || !state.client || !state.client.connected) return;
    showNotice('');

    const dm = text.match(/^\/w\s+(\S+)\s+([\s\S]+)$/);
    if (dm) {
      state.client.publish({
        destination: '/app/chat.private',
        headers: { 'content-type': 'application/json' },
        body: JSON.stringify({ to: dm[1], text: dm[2] }),
      });
    } else if (state.room) {
      state.client.publish({
        destination: `/app/chat.send/${state.room.id}`,
        headers: { 'content-type': 'application/json' },
        body: JSON.stringify({ text }),
      });
    }
    els.messageInput.value = '';
    state.lastTypingSent = 0;
  });

  restoreSession();
})();
