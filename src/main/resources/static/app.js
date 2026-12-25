// LiveChat client. Plain JavaScript, no build step.
// Flow: POST /api/login -> JWT -> open WebSocket (STOMP) with the JWT in the CONNECT frame
//       -> subscribe to room topics -> publish join/send/typing frames.
// SECURITY: all user text is inserted with textContent (never innerHTML), so it cannot run as HTML.

(() => {
  const $ = (id) => document.getElementById(id);
  const els = {
    loginView: $('login-view'), chatView: $('chat-view'),
    loginForm: $('login-form'), username: $('username'), loginError: $('login-error'),
    me: $('me'), status: $('status'),
    rooms: $('rooms'), roomForm: $('room-form'), roomName: $('room-name'),
    online: $('online'), roomTitle: $('room-title'),
    messages: $('messages'), typing: $('typing'), chatError: $('chat-error'),
    messageForm: $('message-form'), messageInput: $('message-input'), sendBtn: $('send-btn'),
  };

  const state = {
    token: null, user: null, client: null,
    room: null,            // { id, name }
    roomSubs: [],          // active subscriptions for the current room
    typingTimers: new Map(),
    lastTypingSent: 0,
  };

  // ---------- helpers ----------
  const setStatus = (text, cls) => { els.status.textContent = text; els.status.className = 'badge ' + (cls || ''); };
  const showError = (el, text) => { el.textContent = text || ''; };
  const time = (iso) => new Date(iso).toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' });

  async function api(path, options = {}) {
    const headers = { 'Content-Type': 'application/json', ...(options.headers || {}) };
    if (state.token) headers.Authorization = 'Bearer ' + state.token;
    const res = await fetch(path, { ...options, headers });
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

  // ---------- login ----------
  els.loginForm.addEventListener('submit', async (e) => {
    e.preventDefault();
    showError(els.loginError, '');
    try {
      const { token, username } = await api('/api/login', {
        method: 'POST', body: JSON.stringify({ username: els.username.value.trim() }),
      });
      state.token = token;
      state.user = username;
      els.me.textContent = username;
      els.loginView.classList.add('hidden');
      els.chatView.classList.remove('hidden');
      connect();
      loadRooms();
    } catch (err) {
      showError(els.loginError, err.message);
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
      showError(els.chatError, '');
      // Private per-user destinations
      client.subscribe('/user/queue/errors', (m) => showError(els.chatError, JSON.parse(m.body).message));
      client.subscribe('/user/queue/private', (m) => {
        const p = JSON.parse(m.body);
        const mine = p.from.toLowerCase() === state.user.toLowerCase();
        addMessage({
          who: mine ? `(private to ${p.to})` : `(private from ${p.from})`,
          text: p.text, when: p.sentAt, cls: 'private',
        });
      });
      // After a reconnect the server forgot our rooms, so re-join the current one.
      if (state.room) enterRoom(state.room, { keepMessages: true });
    };
    client.onWebSocketClose = () => setStatus('reconnecting...', 'connecting');
    client.onStompError = (frame) => {
      const msg = frame.headers.message || 'Connection rejected';
      showError(els.chatError, msg);
      if (/UNAUTHORIZED|USERNAME_TAKEN/.test(msg)) {
        client.deactivate();            // do not keep retrying a rejected login
        setStatus('offline', '');
      }
    };
    client.activate();
    state.client = client;
  }

  // ---------- rooms ----------
  async function loadRooms() {
    try {
      renderRooms(await api('/api/rooms'));
    } catch (err) { showError(els.chatError, err.message); }
  }

  function renderRooms(rooms) {
    els.rooms.replaceChildren();
    rooms.forEach((room) => {
      const li = document.createElement('li');
      if (state.room && state.room.id === room.id) li.classList.add('active');
      const name = document.createElement('span');
      name.textContent = '# ' + room.name;
      const count = document.createElement('span');
      count.className = 'count';
      count.textContent = room.online;
      li.append(name, count);
      li.addEventListener('click', () => enterRoom({ id: room.id, name: room.name }));
      els.rooms.appendChild(li);
    });
  }

  els.roomForm.addEventListener('submit', async (e) => {
    e.preventDefault();
    const name = els.roomName.value.trim();
    if (!name) return;
    try {
      await api('/api/rooms', { method: 'POST', body: JSON.stringify({ name }) });
      els.roomName.value = '';
      showError(els.chatError, '');
      loadRooms();
    } catch (err) { showError(els.chatError, err.message); }
  });

  async function enterRoom(room, { keepMessages = false } = {}) {
    if (!state.client || !state.client.connected) return;
    // leave the previous room
    if (state.room && state.room.id !== room.id) {
      state.client.publish({ destination: `/app/room.leave/${state.room.id}` });
    }
    state.roomSubs.forEach((s) => s.unsubscribe());
    state.roomSubs = [];
    state.room = room;
    els.roomTitle.textContent = '# ' + room.name;
    els.typing.textContent = '';
    els.messageInput.disabled = false;
    els.sendBtn.disabled = false;
    els.messageInput.focus();
    showError(els.chatError, '');

    if (!keepMessages) {
      els.messages.replaceChildren();
      try {
        const history = await api(`/api/rooms/${room.id}/messages`);
        history.forEach((m) => addMessage({ who: m.sender, text: m.text, when: m.sentAt,
          cls: m.sender.toLowerCase() === state.user.toLowerCase() ? 'me' : '' }));
      } catch (err) { showError(els.chatError, err.message); }
    }

    // Subscribe BEFORE joining so we do not miss our own join/presence event.
    const c = state.client;
    state.roomSubs.push(
      c.subscribe(`/topic/room.${room.id}.messages`, (m) => {
        const msg = JSON.parse(m.body);
        addMessage({ who: msg.sender, text: msg.text, when: msg.sentAt,
          cls: msg.sender.toLowerCase() === state.user.toLowerCase() ? 'me' : '' });
        clearTyping(msg.sender);
      }),
      c.subscribe(`/topic/room.${room.id}.presence`, (m) => {
        const ev = JSON.parse(m.body);
        renderOnline(ev.onlineUsers);
        if (ev.user.toLowerCase() !== state.user.toLowerCase()) {
          addMessage({ text: `${ev.user} ${ev.type === 'JOINED' ? 'joined' : 'left'}`, cls: 'system' });
        }
        loadRooms();   // refresh the online counts
      }),
      c.subscribe(`/topic/room.${room.id}.typing`, (m) => {
        const ev = JSON.parse(m.body);
        if (ev.user.toLowerCase() !== state.user.toLowerCase()) showTyping(ev.user);
      }),
    );
    c.publish({ destination: `/app/room.join/${room.id}` });
    loadRooms();
  }

  function renderOnline(users) {
    els.online.replaceChildren();
    users.forEach((u) => {
      const li = document.createElement('li');
      const dot = document.createElement('span');
      dot.className = 'dot';
      dot.textContent = '●';
      const name = document.createElement('span');
      name.textContent = u;
      li.append(name);
      li.prepend(dot);
      if (u.toLowerCase() !== state.user.toLowerCase()) {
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
  const typingUsers = new Set();
  function renderTyping() {
    const names = [...typingUsers];
    els.typing.textContent = names.length === 0 ? ''
      : names.length === 1 ? `${names[0]} is typing...` : `${names.join(', ')} are typing...`;
  }
  function showTyping(user) {
    typingUsers.add(user);
    renderTyping();
    clearTimeout(state.typingTimers.get(user));
    state.typingTimers.set(user, setTimeout(() => clearTyping(user), 3000));
  }
  function clearTyping(user) {
    typingUsers.delete(user);
    clearTimeout(state.typingTimers.get(user));
    renderTyping();
  }

  els.messageInput.addEventListener('input', () => {
    // throttle: at most one typing event every 2 seconds
    const now = Date.now();
    if (state.room && state.client && state.client.connected && now - state.lastTypingSent > 2000
        && !els.messageInput.value.startsWith('/w ')) {
      state.lastTypingSent = now;
      state.client.publish({ destination: `/app/chat.typing/${state.room.id}` });
    }
  });

  // ---------- sending ----------
  els.messageForm.addEventListener('submit', (e) => {
    e.preventDefault();
    const text = els.messageInput.value.trim();
    if (!text || !state.client || !state.client.connected) return;
    showError(els.chatError, '');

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
  });
})();
