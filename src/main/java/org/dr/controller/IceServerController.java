package org.dr.controller;

import java.util.Map;

import lombok.RequiredArgsConstructor;
import org.dr.service.IceServerService;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CrossOrigin;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/calls")
@CrossOrigin("*")
@RequiredArgsConstructor
public class IceServerController {
    private final IceServerService iceServerService;

    @GetMapping("/ice-servers")
    public ResponseEntity<Map<String, Object>> getIceServers() {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(iceServerService.getIceServers());
    }
}