# 🚀 chatInLove - Real-time Chat Backend

A production-ready **Spring Boot 3** backend for a full-featured chat application with real-time messaging, device sessions, WebSocket support, and WebRTC call signaling.

## ✨ Features

✅ **Authentication & Security**
- JWT-based stateless authentication (15-minute access tokens, 7-day refresh tokens)
- Device session tracking and management
- Email normalization and unique constraints
- BCrypt password hashing
- Automatic token refresh mechanism

✅ **Real-time Messaging**
- STOMP/WebSocket protocol with Spring Messaging
- Private 1-to-1 conversations
- Group chat (extensible)
- Cursor-based pagination for message history
- Real-time typing indicators
- Message editing and soft deletion
- Read status tracking

✅ **Conversation Management**
- Automatic private key generation for privacy
- Conversation member roles (OWNER, ADMIN, MEMBER)
- Active membership tracking (joinedAt, leftAt)
- Last message tracking for sorting

- **Device Sessions**
- Track which devices user is logged in on
- Device identification (name, type, OS)
- IP address tracking
- Session revocation capability
- Automatic token cleanup on expiry

✅ **System Notifications, Bot Platform & SOC**
- **Official `In Love` System Notification Account (`@in_love`)**: Auto-provisioned read-only conversation (`InLoveOfficialBotInitializer` + `SystemNotificationService` + `LoginNotificationLocalizer`) with the In Love logo (`/dashboard/assets/inlove-logo.png`) that sends human-friendly, multi-language (`en`, `km`, `zh`, `vi`, `ja`, `ko`, `fr`, `es`) login security alerts to existing devices while hiding/excluding those alerts from the newly logged-in `DeviceSession` (plus `PUT/PATCH /api/auth/language` user preference, 24-hour new-device session termination lock, and `ReservedIdentityValidator` anti-impersonation checks)
- **Native `@system_bot` SOC Console**: Auto-provisioned (`SystemBotInitializer`) with Command Pattern (`org.dr.service.socbot.SocBotCommand`) for `/status`, `/soc`, `/blocked`, `/attackers`, `/ban`, `/unban`, `/purge`
- **Conversation Permissions & Bot Capabilities**: Server-enforced `ConversationPermissionPolicy` (`allowCalls`, `allowVoice`, `allowFiles`, `allowGroupInvite`, `allowUserMessages`) plus `CALL_REJECTED_PERMISSION` blocking on `PENDING`/`REJECTED` private chat requests
- **Bot Media Gateway, Typing Indicator, Free Quotas, Verified Badges & Premium Plans**: Bots can send images/PDFs/voice via `POST /api/bot-api/sendMedia` or `mediaUrl` on `POST /api/bot-api/sendMessage`, broadcast real-time typing/recording indicators via `POST /api/bot-api/sendChatAction`, mark user messages as read via `POST /api/bot-api/markRead` (and automatically on bot typing/reply), owners can update bot avatar via `POST /api/bots/{botId}/profile-image`, users can discover official/featured bots via `GET /api/bots/featured`, receive user attachment metadata (`messageType`, `fileUrl`, `fileName`, `mimeType`, `fileSize`), group/reply context (`conversationType`, `replyToMessageId`, `replyToSenderId`, `replyToMessage`), and `sender.plan` (`FREE`/`PREMIUM`) in `BotWebhookUpdatePayload` (with `receiveAllGroupMessages` opt-in for adaptive group AI bots), enforce monthly free-tier limits via `BotEntitlementService` (`GET /api/bot-api/users/{userId}/entitlement`, `POST /api/bot-api/users/{userId}/consume-quota`, `PATCH /api/dashboard/users/{userId}/plan`, `DELETE /api/dashboard/users/{userId}/bot-quota`), and carry verified/featured flags (`isVerified`, `isFeatured` toggled via `PATCH /api/dashboard/bots/{botId}/verify|featured`)
- **Bakong KHQR Premium Billing**: `BillingService` + `KhqrPayloadGenerator` + `BakongVerificationClient` (`GET /api/billing/plans`, `POST /api/billing/checkout`, `GET /api/billing/orders/my`, `POST /api/billing/orders/{orderId}/verify`, plus Admin endpoints `GET /api/dashboard/billing/orders` and `POST /api/dashboard/billing/orders/{orderId}/approve|reject`, configured via `app.billing.bakong.account-id` and `app.billing.bakong.token`)
- **User Coding Integrations (GitHub OAuth & Local Code Bridge)**: Per-user encrypted GitHub OAuth (`GET /api/integrations/github/connect`, `GET /api/integrations/github/callback`, `GET /api/integrations/github/status`, `DELETE /api/integrations/github`) and paired local CLI Code Bridge (`POST /api/code-bridge/pair`, `GET /api/code-bridge/poll`, `POST /api/code-bridge/commands/{commandId}/result`, `POST /api/integrations/code-bridge/pair`, `GET/DELETE /api/integrations/code-bridge`), exposed exclusively to official bots via `/api/bot-api/users/{userId}/github/**` and `/api/bot-api/users/{userId}/code-bridge/**`
- **Modular SOLID Architecture**: Focused packages for `service/policy/`, `service/socbot/`, `service/export/`, `service/security/`, `service/call/`, `ws/signal/`, and `static/dashboard/js/views/database/`

✅ **Error Handling**
- Consistent error response format
- 401 for authentication errors (not 403)
- Comprehensive exception handling with `@RestControllerAdvice`
- Validation error messages
- Transaction management for data integrity

✅ **API Standards**
- RESTful endpoints for all operations
- STOMP/WebSocket for real-time features
- Pagination support (REST and WebSocket)
- Proper HTTP status codes
- CORS enabled for all origins
- Request/response validation with Jakarta validation

---

## 📁 Project Structure

```
chat-love-in/
├── src/main/java/org/dr/
│   ├── config/                      # Configuration
│   │   ├── SecurityConfig.java
│   │   ├── WebSocketConfig.java
│   │   ├── JwtProperties.java
│   │   └── ChatProperties.java
│   │
│   ├── controller/                  # REST Controllers
│   │   ├── AuthController.java
│   │   └── ConversationController.java
│   │
│   ├── ws/                          # WebSocket Controllers
│   │   ├── ChatSocketController.java
│   │   └── JwtChannelInterceptor.java
│   │
│   ├── service/                     # Business Logic
│   │   ├── AuthenticationService.java
│   │   ├── JwtService.java
│   │   ├── DeviceSessionService.java
│   │   ├── ConversationService.java
│   │   └── MessageService.java
│   │
│   ├── repository/                  # Data Access
│   │   ├── UserRepository.java
│   │   ├── DeviceSessionRepository.java
│   │   ├── ConversationRepository.java
│   │   ├── ConversationMemberRepository.java
│   │   ├── MessageRepository.java
│   │   ├── GroupInviteRepository.java
│   │   └── InviteLinkRepository.java
│   │
│   ├── model/                       # JPA Entities
│   │   ├── User.java
│   │   ├── DeviceSession.java
│   │   ├── Conversation.java
│   │   ├── ConversationMember.java
│   │   ├── Message.java
│   │   ├── GroupInvite.java
│   │   ├── InviteLink.java
│   │   └── enums/
│   │       ├── UserRole.java
│   │       ├── ConversationType.java
│   │       ├── ConversationMemberRole.java
│   │       ├── MessageType.java
│   │       ├── DeviceType.java
│   │       ├── CallType.java
│   │       ├── CallStatus.java
│   │       └── InviteStatus.java
│   │
│   ├── dto/                         # Data Transfer Objects
│   │   ├── request/
│   │   │   ├── RegisterRequest.java
│   │   │   ├── LoginRequest.java
│   │   │   ├── RefreshTokenRequest.java
│   │   │   ├── SendMessageRequest.java
│   │   │   ├── CreatePrivateConversationRequest.java
│   │   │   ├── CreateGroupRequest.java
│   │   │   ├── InviteUsersRequest.java
│   │   │   └── CreateInviteLinkRequest.java
│   │   └── response/
│   │       ├── AuthResponse.java
│   │       ├── UserResponse.java
│   │       ├── DeviceSessionResponse.java
│   │       ├── ConversationResponse.java
│   │       ├── ConversationMemberResponse.java
│   │       ├── MessageResponse.java
│   │       ├── GroupInviteResponse.java
│   │       ├── InviteLinkResponse.java
│   │       └── ErrorResponse.java
│   │
│   ├── exception/                   # Exception Handling
│   │   ├── GlobalExceptionHandler.java
│   │   ├── ResourceNotFoundException.java
│   │   ├── InvalidCredentialsException.java
│   │   ├── DuplicateResourceException.java
│   │   └── UnauthorizedException.java
│   │
│   ├── util/                        # Utilities
│   │   ├── JwtFilter.java
│   │   └── TokenGenerator.java
│   │
│   └── ChatLoveInApplication.java   # Main Application
│
├── src/main/resources/
│   └── application.properties       # Configuration
│
├── pom.xml                          # Maven Dependencies
├── API_DOCUMENTATION.md             # Complete API Spec
├── FRONTEND_PROTOCOL.md             # Frontend Integration Guide
├── FRONTEND_QUICK_START.md          # Quick Start for Frontend Dev
└── README.md                        # This file
```

---

## 🚀 Quick Start

### Prerequisites
- Java 17+
- PostgreSQL 12+
- Maven 3.8+

### Setup

1. **Clone and navigate:**
   ```bash
   cd ChatInLove
   ```

2. **Setup database:**
   ```bash
   # Create database
   createdb chatinlove
   
   # Or use Docker:
   docker run -d \
     --name postgres \
     -e POSTGRES_DB=chatinlove \
     -e POSTGRES_PASSWORD=postgres \
     -p 5432:5432 \
     postgres:15
   ```

3. **Configure the database and JWT:**
   
   `src/main/resources/application.properties` reads the following environment
   variables. Set them in your shell or deployment provider instead of
   committing credentials:

   ```bash
   export SPRING_DATASOURCE_URL='jdbc:postgresql://localhost:5432/chatinlove'
   export SPRING_DATASOURCE_USERNAME=postgres
   export SPRING_DATASOURCE_PASSWORD=postgres
   export APP_FIREBASE_CREDENTIALS_JSON='...'
   ```

   Set a production JWT secret in the configuration used by your environment:

   ```properties
   app.jwt.secret=your-secret-key-min-32-chars
   app.jwt.expiration-minutes=15
   app.jwt.refresh-expiration-days=7
   ```

4. **Build and run:**
   ```bash
   bash mvnw clean package
   bash mvnw spring-boot:run
   ```

   The server starts on `http://localhost:2026` by default. Set `PORT` to
   override it.

5. **Test endpoint:**
   ```bash
   curl http://localhost:2026/api/auth/principal \
     -H "Authorization: Bearer {token}"
   ```

---

## 📚 Documentation

### For Frontend Developers
Start here to integrate with this backend:

1. **[FRONTEND_QUICK_START.md](./FRONTEND_QUICK_START.md)** - Get chat working in 5 minutes
2. **[FRONTEND_PROTOCOL.md](./FRONTEND_PROTOCOL.md)** - Detailed protocol specifications
3. **[API_DOCUMENTATION.md](./API_DOCUMENTATION.md)** - Complete API reference

### For Backend Developers
Extend and maintain the backend:

1. **[API_DOCUMENTATION.md](./API_DOCUMENTATION.md)** - Full endpoint documentation
2. **Javadoc** - Inline code documentation
3. **README.md** - This file

---

## 🔐 Authentication

### Flow
```
User Input → Register/Login → Device Session Created → Tokens Returned
                                    ↓
                            JWT Validation on Each Request
                                    ↓
                            Token Refresh Before Expiry
                                    ↓
                            Logout/Revoke Session
```

### Tokens
- **Access Token**: 15 minutes, includes session ID (`sid`)
- **Refresh Token**: 7 days, used to get new access tokens
- **Stored Securely**: Device session tracks refresh token hash

---

## 💬 Real-time Chat

### STOMP Destinations

**Send Message:**
```
Client: /app/chat.send/{conversationId}
Server: /topic/conversations/{conversationId}
```

**Typing Indicator:**
```
Client: /app/chat.typing/{conversationId}
Server: /topic/conversations/{conversationId}/typing
```

**Notifications:**
```
Server: /user/queue/notifications
```

### Message Lifecycle
```
Frontend sends → REST API save to DB → Broadcast via WebSocket → 
Frontend receives → Display in UI → Mark as read
```

---

## 🗄️ Database Schema

### Key Tables
- `users` - User accounts with email unique constraint
- `device_sessions` - Track logged-in devices with refresh token hash
- `conversations` - 1-to-1 (privateKey) and group chats
- `conversation_members` - Conversation membership with roles
- `messages` - Chat messages with soft delete (deletedAt)
- `group_invites` - Pending/accepted/declined invites
- `invite_links` - Secure invite links with expiry

All IDs are UUIDs (String type) for security and scalability.

---

## 🛡️ Security Features

✅ **JWT Authentication**
- HMAC-SHA256 signing
- Session ID in token claims
- Token validation on every request

✅ **Authorization**
- Membership checks (only members can read/send)
- Role-based access (OWNER/ADMIN/MEMBER)
- Device session validation (reject revoked sessions)

✅ **Input Validation**
- Jakarta validation annotations on all DTOs
- Email normalization (trim, lowercase)
- Consistent error responses

✅ **HTTP Security**
- Stateless sessions (no server-side storage)
- CSRF disabled (JWT protection)
- CORS enabled for frontend
- 401 returned for unauthenticated requests (not 403)

---

## 📊 API Statistics

### REST Endpoints: 20+
- 8 Authentication endpoints
- 5 Conversation endpoints
- 7 Message endpoints
- (Future: Group management, calls)

### WebSocket Endpoints: 3
- Message sending (`/app/chat.send`)
- Typing notifications (`/app/chat.typing`)
- Personal notifications (`/user/queue/notifications`)

### Response Formats
- List responses: Page with `content`, `totalPages`, `totalElements`
- Error responses: Consistent JSON with `status`, `error`, `message`

---

## 🔄 Data Flow Examples

### Register → Login → Send Message

```
1. POST /api/auth/register
   → User created
   → Device session created
   → Tokens returned

2. Store accessToken and refreshToken locally

3. GET /api/conversations/private
   → Create conversation with friend
   → Returns conversation object

4. GET /api/conversations/{id}/messages
   → Load message history

5. Connect WebSocket with accessToken
   → Subscribe to /topic/conversations/{id}

6. Send message via /app/chat.send/{id}
   → Message saved to DB
   → Broadcasted to all subscribers
   → Received real-time in UI
```

---

## 🧪 Testing

### Test REST API
```bash
# Register
curl -X POST http://localhost:2026/api/auth/register \
  -H "Content-Type: application/json" \
  -d '{
    "email": "test@example.com",
    "username": "testuser",
    "password": "Test123!"
  }'

# Login
curl -X POST http://localhost:2026/api/auth/login \
  -H "Content-Type: application/json" \
  -d '{
    "email": "test@example.com",
    "password": "Test123!"
  }'

# Get conversations (use returned accessToken)
curl http://localhost:2026/api/conversations \
  -H "Authorization: Bearer {accessToken}"
```

### Test WebSocket
Use browser DevTools or Postman WebSocket client:
```
URL: ws://localhost:2026/chat
Header: Authorization: Bearer {accessToken}
```

---

## 🚀 Performance Considerations

- **Pagination**: All list endpoints support pagination
- **Cursor Pagination**: Messages use `before` parameter to efficiently load history
- **Lazy Loading**: Only load active conversations' messages
- **Indexing**: Database indexes on foreign keys, email, unique constraints
- **Connection Pooling**: HikariCP for database connections

---

## 🐛 Troubleshooting

### WebSocket Connection Failed
```
Problem: Can't connect to /chat
Solution: Check JWT is valid, Authorization header format: "Bearer {token}"
```

### 401 Unauthorized
```
Problem: All requests return 401
Solution: Token expired, call POST /api/auth/refresh or login again
```

### Message Not Real-time
```
Problem: Messages appear after page refresh, not real-time
Solution: Check WebSocket subscription destination and connection status
```

### Database Connection Error
```
Problem: Can't connect to PostgreSQL
Solution: 
- Ensure PostgreSQL is running
- Check connection string in application.properties
- Verify database exists and user has permissions
```

---

## 📋 Roadmap

### ✅ Completed
- [x] Authentication with device sessions
- [x] JWT token management
- [x] 1-to-1 conversations
- [x] Real-time messaging
- [x] WebSocket STOMP support
- [x] Message editing/deletion
- [x] Read status tracking

### ✅ Also implemented
- [x] Group conversations and invitations
- [x] Invite links with expiry
- [x] 1-to-1 and group WebRTC signaling
- [x] Call sessions and push notifications
- [x] File uploads and media streaming

### 📅 Planned
- [ ] STUN/TURN and SFU production infrastructure
- [ ] Message search and reactions
- [ ] User blocking and admin dashboard

---

## 📞 Support

### Check These First
1. Is the backend running? `bash mvnw spring-boot:run`
2. Is PostgreSQL running? `psql -U postgres -d chatinlove`
3. Is the JWT token valid? Check expiry time
4. Are WebSocket headers correct? Check Authorization format
5. Check browser console for errors
6. Check server logs: `tail -f logs/app.log`

### Common Fixes
```bash
# Clean build if facing compilation errors
bash mvnw clean compile

# Rebuild database schema
# (Update SQL in application.properties: ddl-auto=create)

# Check server is listening
lsof -i :8080

# View logs with grep
grep ERROR logs/app.log
```

---

## 📄 License

This project is part of the chatInLove application suite.

---

## 📝 Notes

- **JWT Secret**: Change in production! Use environment variable.
- **Database**: Migrate to PostgreSQL for production
- **CORS**: Set specific origins instead of "*" in production
- **Logging**: Configure proper log levels per environment
- **Monitoring**: Add application metrics and health checks
- **Rate Limiting**: Implement per-user and per-IP rate limits

---

## 🎯 Next Steps

### For Frontend Team
1. Read [FRONTEND_QUICK_START.md](./FRONTEND_QUICK_START.md)
2. Setup React/Angular/Vue project
3. Implement login/register UI
4. Integrate WebSocket
5. Test with backend

### For Backend Team
1. Extend with group chat features (Step 4)
2. Implement call signaling (Step 5)
3. Add unit and integration tests
4. Setup CI/CD pipeline
5. Deploy to staging/production

---

**Built with ❤️ using Spring Boot 3, Java 17, PostgreSQL**

**Last Updated:** November 18, 2026
**Version:** 1.0.0-SNAPSHOT

## Architecture

The backend separates HTTP resource operations from real-time messaging. JWT
authentication protects REST requests through `JwtFilter` and authenticates
STOMP `CONNECT` frames through `JwtChannelInterceptor`. Controllers delegate
business rules to services, which persist users, conversations, messages,
sessions, calls, and upload metadata through JPA repositories. Flyway applies
database migrations before the application serves requests.

```mermaid
classDiagram
    class AuthController
    class ConversationController
    class ChatSocketController
    class SignalingController
    class JwtFilter
    class JwtChannelInterceptor
    class AuthenticationService
    class ConversationService
    class MessageService
    class CallSessionService
    class JPARepositories
    class PostgreSQL
    class STOMPBroker
    class WebRTCClients

    AuthController --> AuthenticationService
    ConversationController --> ConversationService
    ConversationController --> MessageService
    ChatSocketController --> MessageService
    SignalingController --> CallSessionService
    JwtFilter --> AuthController
    JwtChannelInterceptor --> ChatSocketController
    JwtChannelInterceptor --> SignalingController
    AuthenticationService --> JPARepositories
    ConversationService --> JPARepositories
    MessageService --> JPARepositories
    CallSessionService --> JPARepositories
    JPARepositories --> PostgreSQL
    ChatSocketController --> STOMPBroker
    SignalingController --> STOMPBroker
    WebRTCClients --> STOMPBroker
```

### Request and call flows

```mermaid
sequenceDiagram
    participant Client
    participant REST as REST Controller
    participant Service
    participant DB as PostgreSQL
    participant WS as STOMP /chat
    participant Peer as WebRTC Peer

    Client->>REST: POST /api/auth/login
    REST->>Service: authenticate credentials
    Service->>DB: load user and device session
    DB-->>Service: user/session
    Service-->>Client: access + refresh tokens
    Client->>WS: STOMP CONNECT with Bearer token
    Client->>WS: /app/chat.send/{conversationId}
    WS->>Service: validate membership and save message
    Service->>DB: persist message
    WS-->>Client: /topic/conversations/{conversationId}
    Client->>WS: /app/signal/{targetUserId}
    WS-->>Peer: /user/{targetUserId}/queue/signal
    Client<<->>Peer: WebRTC media after offer/answer/ICE
```

## Problems and solutions

| Problem | Solution in this backend |
| --- | --- |
| REST requests and WebSocket messages need the same authenticated identity. | `JwtFilter` validates REST Bearer tokens, while `JwtChannelInterceptor` validates the Bearer token in the STOMP `CONNECT` frame. |
| Messages must be durable but also arrive immediately. | `MessageService` persists through JPA, and `ChatSocketController` broadcasts the saved response to conversation topics and user queues. |
| WebRTC media should not pass through the application server. | `SignalingController` relays offers, answers, and ICE candidates over STOMP; peers exchange the audio/video stream directly. |
| Users may connect from several devices or reconnect after a missed call. | Device sessions and `CallSessionService` persist session state, while presence and FCM services replay or notify about incoming calls. |
| Large media uploads can exceed a single request or need later playback. | Chunked upload endpoints, resumable sessions, and media streaming/HLS controllers handle uploads and playback separately from chat messages. |

## Deployment and tests

`Dockerfile` builds the application with Maven and runs the Java 17 image.
`render.yaml` deploys that image as the `chat-love-in` web service. Render
sets `PORT=10000`; the application reads `PORT`, so the same image works
locally with the default `2026` or on Render without changing source code.

```bash
docker build -t chat-love-in .
docker run --rm -p 2026:2026 \
  -e SPRING_DATASOURCE_URL='jdbc:postgresql://host.docker.internal:5432/chatinlove' \
  -e SPRING_DATASOURCE_USERNAME=postgres \
  -e SPRING_DATASOURCE_PASSWORD=postgres \
  chat-love-in
```

### Runtime security controls (STOMP, E2EE, and signaling)

The controls below start in safe rollout mode (`log` / `false`) so legacy clients are not broken while warnings are audited in logs. Set them to `enforce` / `true` once all active clients are upgraded:

| Property (`application.properties`) | Environment variable | Default | Behavior |
| --- | --- | --- | --- |
| `app.ws.subscribe-authz.mode` | `APP_WS_SUBSCRIBE_AUTHZ_MODE` | `log` | `off \| log \| enforce` for default-deny STOMP `SUBSCRIBE` authorization (`/user/queue/**`, active-member `/topic/conversations/{id}*`, call participant `/topic/call/{sessionId}`, and `/topic/presence`). |
| `app.ws.presence-topic.allow-all` | `APP_WS_PRESENCE_TOPIC_ALLOW_ALL` | `true` | Allows `/topic/presence` subscriptions for any authenticated user when `true`. |
| `app.e2ee.enforce` | `APP_E2EE_ENFORCE` | `false` | When `true`, rejects unencrypted non-bot `TEXT`, `IMAGE`, and `VIDEO` messages (and unallowed algorithms) with HTTP `400` `{"error":"E2EE_REQUIRED",...}`. Downgrading an encrypted message during `editMessage` is always rejected. |
| `app.e2ee.allowed-algorithms` | `APP_E2EE_ALLOWED_ALGORITHMS` | `X25519-AES-GCM` | Comma-separated allowlist of accepted `encryptionAlgorithm` values. |
| `app.signal.mode` | `APP_SIGNAL_MODE` | `log` | `off \| log \| enforce` for `/app/signal/{targetUserId}` relay allowlist and shared-accepted-conversation (`canSignal`) checks. Server-only types (`INCOMING_CALL`, `CANCEL_RINGING`, `GROUP_CALL_STARTED`, `CALL_SESSION_CREATED`, `CALLEE_RINGING`, etc.) are always blocked from client relays. |
| `app.signal.relay-allowlist` | `APP_SIGNAL_RELAY_ALLOWLIST` | `ICE_CANDIDATE,ice-candidate,CALL_ICE_CANDIDATE,CANDIDATE,CALL_MUTE,CALL_VIDEO_TOGGLE,CALL_RINGING,ping,end-call` | Comma-separated allowlist for client-relayed `default` signal types. |
| `app.signal.key-sync-max-per-minute` | `APP_SIGNAL_KEY_SYNC_MAX_PER_MINUTE` | `5` | Per-user 60-second sliding limit for self-only `E2EE_KEY_SYNC_REQUEST` and `E2EE_KEY_SYNC_BUNDLE` relays. |

Run the automated tests with:

```bash
bash mvnw test
```

The test profile uses an embedded H2 database
(`src/test/resources/application.properties`); production uses PostgreSQL and
Flyway migrations.
