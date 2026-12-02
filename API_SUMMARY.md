# Frontend API Summary

## Authentication

| Method | Endpoint | Purpose |
|---|---|---|
| `POST` | `/api/auth/register` | Register user |
| `POST` | `/api/auth/login` | Login |
| `POST` | `/api/auth/refresh` | Refresh access token |
| `GET` | `/api/users/me` | Get current user |
| `GET` | `/api/users/device-sessions` | Get active devices |
| `POST` | `/api/users/logout` | Logout current session |
| `POST` | `/api/users/logout-all` | Logout all sessions |
| `DELETE` | `/api/users/device-sessions/{sessionId}` | Revoke a device session |

Send authenticated requests with:

```http
Authorization: Bearer <accessToken>
```

## Conversations

| Method | Endpoint | Purpose |
|---|---|---|
| `GET` | `/api/conversations` | Get conversations |
| `GET` | `/api/conversations/requests` | Get conversation requests |
| `POST` | `/api/conversations/{id}/accept` | Accept conversation request |
| `POST` | `/api/conversations/{id}/reject` | Reject conversation request |
| `GET` | `/api/conversations/{id}` | Get conversation details |
| `POST` | `/api/conversations/private` | Create/private conversation |
| `POST` | `/api/conversations/group` | Create group conversation |
| `POST` | `/api/conversations/{id}/read-all` | Mark conversation as read |

## Messages

| Method | Endpoint | Purpose |
|---|---|---|
| `GET` | `/api/conversations/last/{id}/messages` | Get recent messages |
| `GET` | `/api/conversations/{id}/messages` | Get paginated messages |
| `POST` | `/api/conversations/{id}/messages` | Send message |
| `PUT` | `/api/conversations/messages/{messageId}` | Edit message |
| `DELETE` | `/api/conversations/messages/{messageId}` | Delete message |
| `POST` | `/api/conversations/{conversationId}/messages/{messageId}/read` | Mark message as read |

## Users and Presence

| Method | Endpoint | Purpose |
|---|---|---|
| `GET` | `/api/users/search` | Search users |
| `GET` | `/api/users/search/{username}` | Search by username |
| `GET` | `/api/users/online` | Get online users |
| `GET` | `/api/users/{userId}/presence` | Get one user's presence |
| `POST` | `/api/users/fcm-token` | Update FCM push token |

Example FCM request:

```json
{
  "fcmToken": "firebase_device_token"
}
```

## Calls

| Method | Endpoint | Purpose |
|---|---|---|
| `POST` | `/api/calls/accept/{sessionId}` | Accept a call |
| `POST` | `/api/calls/reject/{sessionId}` | Reject a call |
| `POST` | `/api/calls/hangup/{sessionId}` | Hang up a call |
| `GET` | `/api/calls/session/{sessionId}` | Get call session details |
| `GET` | `/api/calls/active` | Get current user's open call |
| `POST` | `/api/calls/{id}/end` | End an open call using REST fallback |

Example accept request:

```json
{
  "deviceId": "device-session-id",
  "sdp": {
    "type": "answer",
    "sdp": "..."
  }
}
```

## Files and Media

| Method | Endpoint | Purpose |
|---|---|---|
| `POST` | `/api/files/upload` | Upload a file |
| `POST` | `/api/media/uploads` | Initialize chunked upload |
| `HEAD` | `/api/media/uploads/{uploadId}` | Check upload offset |
| `PATCH` | `/api/media/uploads/{uploadId}` | Upload one chunk |
| `GET` | `/api/media/stream/{uploadId}` | Stream media |
| `GET` | `/api/media/hls/{uploadId}/{segmentName}` | Get HLS segment |
| `GET` | `/storage/v1/object/public/{bucket}/{fileName}` | Public storage proxy |

Chunked upload headers:

```http
Upload-Offset: 0
Content-Type: application/octet-stream
```

## Health

| Method | Endpoint | Purpose |
|---|---|---|
| `GET` | `/health` | Application health |

# WebSocket/STOMP

Connect:

```text
ws://SERVER/chat
```

Use an authorization header on the STOMP `CONNECT` frame:

```json
{
  "Authorization": "Bearer <accessToken>"
}
```

## Client Destinations

| Destination | Purpose |
|---|---|
| `/app/chat.send/{conversationId}` | Send chat message |
| `/app/chat.group/{roomId}` | Send group message |
| `/app/chat.private/{recipientId}` | Send private message |
| `/app/chat.typing/{conversationId}` | Send typing status |
| `/app/signal/{targetUserId}` | Send private call/WebRTC signal |
| `/app/signal/group/{conversationId}` | Send group call signal |

## Private Call Messages

Send to:

```text
/app/signal/{targetUserId}
```

| Message type | Purpose |
|---|---|
| `CALL_OFFER` | Start call |
| `CALL_ANSWER` | Accept call |
| `CALL_REJECT` | Reject call |
| `CALL_CANCEL` | Cancel call |
| `CALL_HANGUP` | Hang up |
| `ping` | Heartbeat |
| `end-call` | End call fallback using WebSocket |

Ping example:

```json
{
  "type": "ping"
}
```

End-call example:

```json
{
  "type": "end-call",
  "callId": "call-session-id"
}
```

## Server Broadcast Destinations

| Destination | Purpose |
|---|---|
| `/user/queue/signal` | Private call/chat signals |
| `/user/queue/private` | Private message updates |
| `/user/queue/conversations` | Conversation updates |
| `/topic/presence` | Online/offline status |
| `/topic/conversations/{conversationId}` | Conversation messages |
| `/topic/conversations/{conversationId}/typing` | Typing notifications |
| `/topic/conversations/{conversationId}/call` | Group call notifications |
| `/topic/call/{callSessionId}` | Private call events |

Pong response:

```json
{
  "type": "pong"
}
```

Call-ended response:

```json
{
  "type": "call-ended",
  "callId": "call-session-id",
  "reason": "TIMEOUT"
}
```

Possible reasons:

```text
TIMEOUT
DISCONNECTED
NO_ANSWER
NORMAL
REJECTED
SERVER_RESTART
```

## Call Status Values

```text
RINGING
ACTIVE
ENDED
MISSED
```

Call rejection uses:

```text
status = ENDED
endReason = REJECTED
``` 
