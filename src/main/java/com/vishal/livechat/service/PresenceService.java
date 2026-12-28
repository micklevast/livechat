package com.vishal.livechat.service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * Who is connected, and who is in which room. Held in memory (presence is rebuilt as clients
 * reconnect, so it needs no table). All methods are synchronized: simple and fine at this scale.
 * To scale to several server instances this state would move to Redis.
 *
 * One account may be connected from several tabs or devices at once (up to a limit). A person counts
 * as "in a room" while at least one of their sessions is in it.
 */
@Service
public class PresenceService {

    /** Result of a disconnect: the user and the rooms they have now completely left (no other tab still in them). */
    public record Departure(String username, List<Long> roomIds) {
    }

    private final int maxSessionsPerUser;
    private final Map<String, String> usernameBySession = new HashMap<>();
    private final Map<String, Set<String>> sessionsByLowerName = new HashMap<>();
    private final Map<Long, Map<String, String>> roomMembers = new HashMap<>();   // roomId -> (sessionId -> username)

    @Autowired
    public PresenceService(@Value("${livechat.limits.max-sessions-per-user:5}") int maxSessionsPerUser) {
        this.maxSessionsPerUser = maxSessionsPerUser;
    }

    public PresenceService() {
        this(5);
    }

    /** Registers a connection. Returns false if this account already has the maximum number of open sessions. */
    public synchronized boolean registerSession(String sessionId, String username) {
        Set<String> sessions = sessionsByLowerName.computeIfAbsent(lower(username), k -> new HashSet<>());
        if (sessions.size() >= maxSessionsPerUser) {
            return false;
        }
        sessions.add(sessionId);
        usernameBySession.put(sessionId, username);
        return true;
    }

    /** The username exactly as the person logged in (case-sensitive routing needs this), if online. */
    public synchronized Optional<String> onlineName(String username) {
        Set<String> sessions = sessionsByLowerName.get(lower(username));
        if (sessions == null || sessions.isEmpty()) {
            return Optional.empty();
        }
        return Optional.ofNullable(usernameBySession.get(sessions.iterator().next()));
    }

    public synchronized boolean isOnline(String username) {
        Set<String> sessions = sessionsByLowerName.get(lower(username));
        return sessions != null && !sessions.isEmpty();
    }

    /** Adds the session to a room and returns the room's online users afterwards. */
    public synchronized List<String> join(Long roomId, String sessionId) {
        String username = usernameBySession.get(sessionId);
        if (username == null) {
            throw ChatException.unauthorized("Not connected");
        }
        roomMembers.computeIfAbsent(roomId, id -> new HashMap<>()).put(sessionId, username);
        return onlineUsers(roomId);
    }

    public synchronized List<String> leave(Long roomId, String sessionId) {
        Map<String, String> members = roomMembers.get(roomId);
        if (members != null) {
            members.remove(sessionId);
            if (members.isEmpty()) {
                roomMembers.remove(roomId);
            }
        }
        return onlineUsers(roomId);
    }

    public synchronized boolean isMember(Long roomId, String sessionId) {
        Map<String, String> members = roomMembers.get(roomId);
        return members != null && members.containsKey(sessionId);
    }

    /** Distinct, alphabetically sorted usernames in a room. */
    public synchronized List<String> onlineUsers(Long roomId) {
        Map<String, String> members = roomMembers.get(roomId);
        if (members == null) {
            return List.of();
        }
        return new ArrayList<>(new TreeSet<>(new HashSet<>(members.values())));
    }

    public synchronized int onlineCount(Long roomId) {
        return onlineUsers(roomId).size();
    }

    /** Takes every session of this user out of a room (they were removed from it). Returns who is still online there. */
    public synchronized List<String> removeUser(Long roomId, String username) {
        Map<String, String> members = roomMembers.get(roomId);
        if (members != null) {
            members.values().removeIf(name -> name.equalsIgnoreCase(username));
            if (members.isEmpty()) {
                roomMembers.remove(roomId);
            }
        }
        return onlineUsers(roomId);
    }

    /** Forgets everyone's presence in a room (used when the room is deleted). */
    public synchronized void clearRoom(Long roomId) {
        roomMembers.remove(roomId);
    }

    /** Removes a session everywhere. Returns null if the session was never registered. */
    public synchronized Departure disconnect(String sessionId) {
        String username = usernameBySession.remove(sessionId);
        if (username == null) {
            return null;   // e.g. a rejected connection: must not touch anybody else's entry
        }
        Set<String> sessions = sessionsByLowerName.get(lower(username));
        if (sessions != null) {
            sessions.remove(sessionId);
            if (sessions.isEmpty()) {
                sessionsByLowerName.remove(lower(username));
            }
        }
        List<Long> left = new ArrayList<>();
        Set<Long> emptyRooms = new HashSet<>();
        for (Map.Entry<Long, Map<String, String>> entry : roomMembers.entrySet()) {
            if (entry.getValue().remove(sessionId) != null) {
                boolean stillThere = entry.getValue().values().stream().anyMatch(u -> u.equalsIgnoreCase(username));
                if (!stillThere) {
                    left.add(entry.getKey());   // only report rooms the person has completely left
                }
            }
            if (entry.getValue().isEmpty()) {
                emptyRooms.add(entry.getKey());
            }
        }
        emptyRooms.forEach(roomMembers::remove);
        return new Departure(username, left);
    }

    private static String lower(String username) {
        return username.toLowerCase(Locale.ROOT);
    }
}
