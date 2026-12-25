package com.vishal.livechat.web;

import com.vishal.livechat.dto.Dtos.CreateRoomRequest;
import com.vishal.livechat.dto.Dtos.MessageResponse;
import com.vishal.livechat.dto.Dtos.RoomResponse;
import com.vishal.livechat.service.ChatException;
import com.vishal.livechat.service.MessageService;
import com.vishal.livechat.service.RoomService;
import com.vishal.livechat.service.TokenService;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/rooms")
public class RoomController {

    private final RoomService rooms;
    private final MessageService messages;
    private final TokenService tokens;

    public RoomController(RoomService rooms, MessageService messages, TokenService tokens) {
        this.rooms = rooms;
        this.messages = messages;
        this.tokens = tokens;
    }

    @GetMapping
    public List<RoomResponse> list() {
        return rooms.list();
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public RoomResponse create(@RequestHeader(value = "Authorization", required = false) String authorization,
                               @Valid @RequestBody CreateRoomRequest request) {
        tokens.verify(TokenService.bearer(authorization))
                .orElseThrow(() -> ChatException.unauthorized("Log in first"));
        return rooms.create(request.name());
    }

    @GetMapping("/{id}/messages")
    public List<MessageResponse> history(@PathVariable Long id,
                                         @RequestParam(required = false) Integer limit) {
        return messages.history(id, limit);
    }
}
