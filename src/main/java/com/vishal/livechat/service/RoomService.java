package com.vishal.livechat.service;

import com.vishal.livechat.domain.Room;
import com.vishal.livechat.dto.Dtos.RoomResponse;
import com.vishal.livechat.repo.RoomRepository;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class RoomService {

    private final RoomRepository rooms;
    private final PresenceService presence;
    private final int maxRooms;

    // Constructor injection: Spring passes in the registered beans (like ASP.NET Core DI).
    public RoomService(RoomRepository rooms, PresenceService presence,
                       @Value("${livechat.limits.max-rooms}") int maxRooms) {
        this.rooms = rooms;
        this.presence = presence;
        this.maxRooms = maxRooms;
    }

    @Transactional(readOnly = true)
    public List<RoomResponse> list() {
        return rooms.findAllByOrderByNameAsc().stream()
                .map(r -> new RoomResponse(r.getId(), r.getName(), presence.onlineCount(r.getId())))
                .toList();
    }

    @Transactional
    public RoomResponse create(String name) {
        String trimmed = name.trim();
        if (rooms.count() >= maxRooms) {
            throw ChatException.conflict("ROOM_LIMIT", "Room limit reached (" + maxRooms + ")");
        }
        if (rooms.existsByNameIgnoreCase(trimmed)) {
            throw ChatException.conflict("ROOM_EXISTS", "A room named '" + trimmed + "' already exists");
        }
        Room saved = rooms.save(new Room(trimmed));
        return new RoomResponse(saved.getId(), saved.getName(), 0);
    }

    @Transactional(readOnly = true)
    public boolean exists(Long roomId) {
        return roomId != null && rooms.existsById(roomId);
    }

    public void requireRoom(Long roomId) {
        if (!exists(roomId)) {
            throw ChatException.notFound("ROOM_NOT_FOUND", "Room " + roomId + " does not exist");
        }
    }
}
