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
import org.springframework.stereotype.Service;

/**
 * Who is connected, and who is in which room. Held in memory (presence is rebuilt as clients
 * reconnect, so it needs no table). All methods are synchronized: simple and fine at this scale.
 * To scale to several server instances this state would move to Redis.
 */
@Service
public class PresenceService {

    /** Result of a disconnect: the user and the rooms they were in. */
    public record Departure(String username, List<Long> roomIds) {
    }

    private final Map<String, String> usernameBySession = new HashMap<>();
    private final Map<String, String> sessionByLowerName = new HashMap<>();
    private final Map<Long, Map<String, String>> roomMembers = new HashMap<>();   // roomId -> (sessionId -> username)

    /** Registers a connection. Returns false if that username is already online. */
    public synchronized boolean registerSession(String sessionId, String username) {
        String key = username.toLowerCase(Locale.ROOT);
        if (sessionByLowerName.containsKey(key)) {
            return false;
        }
        sessionByLowerName.put(key, sessionId);
        usernameBySession.put(sessionId, username);
        return true;
    }

    /** The username exactly as the person logged in (case-sensitive routing needs this), if online. */
    public synchronized Optional<String> onlineName(String username) {
        String sessionId = sessionByLowerName.get(username.toLowerCase(Locale.ROOT));
        return Optional.ofNullable(sessionId).map(usernameBySession::get);
    }

    public synchronized boolean isOnline(String username) {
        return sessionByLowerName.containsKey(username.toLowerCase(Locale.ROOT));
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

    /** Removes a session everywhere. Returns null if the session was never registered. */
    public synchronized Departure disconnect(String sessionId) {
        String username = usernameBySession.remove(sessionId);
        if (username == null) {
            return null;   // e.g. a rejected duplicate login: must not touch the real user's entry
        }
        sessionByLowerName.remove(username.toLowerCase(Locale.ROOT), sessionId);
        List<Long> left = new ArrayList<>();
        Set<Long> emptyRooms = new HashSet<>();
        for (Map.Entry<Long, Map<String, String>> entry : roomMembers.entrySet()) {
            if (entry.getValue().remove(sessionId) != null) {
                left.add(entry.getKey());
            }
            if (entry.getValue().isEmpty()) {
                emptyRooms.add(entry.getKey());
            }
        }
        emptyRooms.forEach(roomMembers::remove);
        return new Departure(username, left);
    }
}
