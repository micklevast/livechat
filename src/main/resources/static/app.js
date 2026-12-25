// LiveChat client. Plain JavaScript, no build step.
// Flow: POST /api/login -> JWT -> open WebSocket (STOMP) with the JWT in the CONNECT frame
//       -> subscribe to room topics -> publish join/send/typing frames.
// SECURITY: all user text is inserted with textContent (never innerHTML), so it cannot run as HTML.
// The server enforces who may enter a private room; this UI only reflects those rules.

(() => {
  const $ = (id) => document.getElementById(id);
  const els = {
    loginView: $('login-view'), chatView: $('chat-view'),
    loginForm: $('login-form'), username: $('username'), password: $('password'), loginError: $('login-error'),
    tabLogin: $('tab-login'), tabRegister: $('tab-register'), loginSubmit: $('login-submit'),
    passwordRule: $('password-rule'), logoutBtn: $('logout-btn'),
    me: $('me'), status: $('status'),
    rooms: $('rooms'), browse: $('browse'), roomForm: $('room-form'), roomName: $('room-name'), roomType: $('room-type'),
    leaveBtn: $('leave-btn'),
    online: $('online'), roomTitle: $('room-title'), roomInfo: $('room-info'),
    inviteForm: $('invite-form'), inviteName: $('invite-name'),
    messages: $('messages'), typing: $('typing'), chatError: $('chat-error'),
    messageForm: $('message-form'), messageInput: $('message-input'), sendBtn: $('send-btn'),
  };

  const state = {
    token: null, user: null, client: null,
    room: null,            // { id, name, visibility, owner }
    roomSubs: [],          // active subscriptions for the current room
    onlineUsers: [],       // users online in the current room
    typing: new Map(),     // user -> timeout handle, for the current room
    lastTypingSent: 0,
  };
  const same = (a, b) => !!a && !!b && a.toLowerCase() === b.toLowerCase();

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
    els.messages.scrollTop = els.messages.scrollHeight;
  }

  function lockInput(locked) {
    els.messageInput.disabled = locked;
    els.sendBtn.disabled = locked;
  }

  // ---------- login / register / logout ----------
  let registerMode = false;

  function setMode(register) {
    registerMode = register;
    els.tabLogin.classList.toggle('active', !register);
    els.tabRegister.classList.toggle('active', register);
    els.loginSubmit.textContent = register ? 'Create account' : 'Log in';
    els.passwordRule.classList.toggle('hidden', !register);
    els.password.autocomplete = register ? 'new-password' : 'current-password';
    showError(els.loginError, '');
  }
  els.tabLogin.addEventListener('click', () => setMode(false));
  els.tabRegister.addEventListener('click', () => setMode(true));

  /** Back to the login screen: close the connection and forget everything about the session. */
  function logout(message) {
    if (state.client) { state.client.deactivate(); state.client = null; }
    state.token = null; state.user = null; state.room = null; state.roomSubs = [];
    state.onlineUsers = [];
    clearAllTyping();
    els.messages.replaceChildren();
    els.rooms.replaceChildren();
    els.online.replaceChildren();
    els.roomTitle.textContent = 'Pick a channel';
    els.roomInfo.textContent = '';
    els.inviteForm.classList.add('hidden');
    els.leaveBtn.classList.add('hidden');
    lockInput(true);
    showNotice('');
    setStatus('offline', '');
    els.password.value = '';
    els.chatView.classList.add('hidden');
    els.loginView.classList.remove('hidden');
    showError(els.loginError, message || '');
  }
  els.logoutBtn.addEventListener('click', () => logout(''));

  els.loginForm.addEventListener('submit', async (e) => {
    e.preventDefault();
    showError(els.loginError, '');
    els.loginSubmit.disabled = true;
    try {
      const { token, username } = await api(registerMode ? '/api/register' : '/api/login', {
        method: 'POST',
        body: JSON.stringify({ username: els.username.value.trim(), password: els.password.value }),
      });
      els.password.value = '';   // do not keep the password in the page
      state.token = token;
      state.user = username;
      els.me.textContent = username;
      els.loginView.classList.add('hidden');
      els.chatView.classList.remove('hidden');
      connect();
      loadRooms();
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
      connectHeaders: { Authorization: 'Bearer ' + state.token },
      reconnectDelay: 3000,            // auto-reconnect
      heartbeatIncoming: 10000,
      heartbeatOutgoing: 10000,
    });

    client.onConnect = () => {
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
      // Room list updates: a new public room, or an invitation to a private one.
      client.subscribe('/topic/rooms', () => loadRooms());
      client.subscribe('/user/queue/rooms', (m) => {
        const room = JSON.parse(m.body);
        loadRooms();
        if (room.visibility === 'PRIVATE' && !same(room.owner, state.user)) {
          showNotice(`You were invited to the private room "${room.name}"`, true);
        }
      });
      // After a reconnect the server forgot our rooms, so re-join the current one.
      if (state.room) enterRoom(state.room, { keepMessages: true });
    };
    client.onWebSocketClose = () => setStatus('reconnecting...', 'connecting');
    client.onStompError = (frame) => {
      const msg = frame.headers.message || 'Connection rejected';
      showNotice(msg, false);
      if (/UNAUTHORIZED|USERNAME_TAKEN/.test(msg)) {
        logout(msg.replace(/^[A-Z_]+:\s*/, ''));   // do not keep retrying a rejected login
      } else {
        // e.g. the server refused a room subscription. The server closes the connection after an
        // ERROR frame, so forget the room; otherwise the auto-reconnect would try it again forever.
        state.room = null;
        lockInput(true);
        els.roomTitle.textContent = 'Pick a channel';
        els.inviteForm.classList.add('hidden');
        els.leaveBtn.classList.add('hidden');
        loadRooms();
      }
    };
    client.activate();
    state.client = client;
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
    rooms.forEach((room) => {
      const li = document.createElement('li');
      if (state.room && state.room.id === room.id) li.classList.add('active');
      const name = document.createElement('span');
      name.textContent = (room.visibility === 'PRIVATE' ? '\u{1F512} ' : '# ') + room.name;
      const count = document.createElement('span');
      count.className = 'count';
      count.textContent = room.online;
      count.title = room.online + ' online';
      li.append(name, count);
      li.addEventListener('click', () => enterRoom(room));
      els.rooms.appendChild(li);
    });
    renderBrowse(allRooms);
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
    if (!room || room.visibility !== 'PUBLIC') return;
    try {
      await api(`/api/rooms/${room.id}/membership`, { method: 'DELETE' });
      leaveCurrentRoom(null);            // tells the room we left and drops its subscriptions
      state.room = null;
      lockInput(true);
      els.messages.replaceChildren();
      els.roomTitle.textContent = 'Pick a channel';
      els.roomInfo.textContent = '';
      els.inviteForm.classList.add('hidden');
      els.leaveBtn.classList.add('hidden');
      renderOnline([]);
      showNotice(`You left "${room.name}". You can rejoin it from the Browse list.`, true);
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

  els.inviteForm.addEventListener('submit', async (e) => {
    e.preventDefault();
    const name = els.inviteName.value.trim();
    if (!name || !state.room) return;
    try {
      await api(`/api/rooms/${state.room.id}/members`, { method: 'POST', body: JSON.stringify({ username: name }) });
      els.inviteName.value = '';
      showNotice(`Invited ${name}`, true);
      refreshRoomInfo();
    } catch (err) { showNotice(err.message, false); }
  });

  async function refreshRoomInfo() {
    const room = state.room;
    els.roomInfo.textContent = '';
    if (!room || room.visibility !== 'PRIVATE') return;
    try {
      const members = await api(`/api/rooms/${room.id}/members`);
      if (state.room && state.room.id === room.id) {
        els.roomInfo.textContent = `Private room. Members: ${members.join(', ')}`;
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
    state.room = { id: room.id, name: room.name, visibility: room.visibility, owner: room.owner };
    els.roomTitle.textContent = (room.visibility === 'PRIVATE' ? '\u{1F512} ' : '# ') + room.name;
    els.inviteForm.classList.toggle('hidden', !(room.visibility === 'PRIVATE' && same(room.owner, state.user)));
    els.leaveBtn.classList.toggle('hidden', room.visibility !== 'PUBLIC');   // private channels cannot be left yet
    lockInput(false);
    els.messageInput.focus();
    showNotice('');
    refreshRoomInfo();
    renderOnline([]);

    if (!keepMessages) {
      els.messages.replaceChildren();
      history.forEach((m) => addMessage({ who: m.sender, text: m.text, when: m.sentAt,
        cls: same(m.sender, state.user) ? 'me' : '' }));
    }

    // Subscribe BEFORE joining so we do not miss our own join/presence event.
    const c = state.client;
    state.roomSubs.push(
      c.subscribe(`/topic/room.${room.id}.messages`, (m) => {
        const msg = JSON.parse(m.body);
        addMessage({ who: msg.sender, text: msg.text, when: msg.sentAt,
          cls: same(msg.sender, state.user) ? 'me' : '' });
        stopTyping(msg.sender);      // a sent message ends that person's "typing"
      }),
      c.subscribe(`/topic/room.${room.id}.presence`, (m) => {
        const ev = JSON.parse(m.body);
        renderOnline(ev.onlineUsers);
        if (ev.type === 'LEFT') stopTyping(ev.user);
        if (!same(ev.user, state.user)) {
          addMessage({ text: `${ev.user} ${ev.type === 'JOINED' ? 'joined' : 'left'}`, cls: 'system' });
        }
        loadRooms();   // refresh the online counts
      }),
      c.subscribe(`/topic/room.${room.id}.typing`, (m) => {
        const ev = JSON.parse(m.body);
        if (!same(ev.user, state.user)) showTyping(ev.user);
      }),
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
          els.messageInput.focus();
        });
      }
      els.online.appendChild(li);
    });
  }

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
})();
