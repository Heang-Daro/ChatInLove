package org.dr.service;

import org.dr.dto.response.*;
import org.dr.exception.UnauthorizedException;
import org.dr.model.CallSession;
import org.dr.model.Conversation;
import org.dr.model.ConversationMember;
import org.dr.model.GroupCallSession;
import org.dr.model.User;
import org.dr.model.enums.CallEndReason;
import org.dr.model.enums.CallSessionStatus;
import org.dr.model.enums.CallType;
import org.dr.model.enums.ConversationMemberRole;
import org.dr.model.enums.ConversationStatus;
import org.dr.model.enums.ConversationType;
import org.dr.model.enums.UserRole;
import org.dr.repository.CallSessionRepository;
import org.dr.repository.ConversationMemberRepository;
import org.dr.repository.ConversationRepository;
import org.dr.repository.GroupCallSessionRepository;
import org.dr.repository.UserRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@ActiveProfiles("test")
@Transactional
public class CallConcurrencyPolicyTest {

    @Autowired
    private CallPolicyService callPolicyService;

    @Autowired
    private CallSessionService callSessionService;

    @Autowired
    private CallSessionRepository callSessionRepo;

    @Autowired
    private GroupCallSessionRepository groupCallSessionRepo;

    @Autowired
    private ConversationRepository conversationRepo;

    @Autowired
    private ConversationMemberRepository conversationMemberRepo;

    @Autowired
    private UserRepository userRepo;

    @BeforeEach
    void setUp() {
        callSessionRepo.deleteAll();
        groupCallSessionRepo.deleteAll();
    }

    @Autowired
    private PresenceService presenceService;

    /** Takeover is only asked when another device of the account is really connected. */
    private void connectTwoDevices(String userId) {
        presenceService.onConnect(userId, "ws-1");
        presenceService.onConnect(userId, "ws-2");
    }

    @AfterEach
    void disconnectPresence() {
        for (String u : List.of("userA", "userB", "userC", "userD")) {
            presenceService.onDisconnect(u, "ws-1");
            presenceService.onDisconnect(u, "ws-2");
        }
    }

    @Test
    @DisplayName("1. Private glare merge: B->A ringing, A initiates call to B => merged into B->A call as ACTIVE")
    void testPrivateGlareMerge() {
        // Setup B -> A ringing call
        CallSession bToA = CallSession.builder()
                .callerId("userB")
                .callerDeviceId("deviceB")
                .receiverId("userA")
                .sdpOffer("offerB")
                .status(CallSessionStatus.RINGING)
                .callType(CallType.AUDIO)
                .expiresAt(Instant.now().plusSeconds(45))
                .build();
        bToA = callSessionRepo.save(bToA);

        // User A initiates call to B
        InitiateCallResult result = callPolicyService.initiatePrivateCall(
                "userA", "deviceA", "userB", "offerA", "AUDIO");

        assertEquals(InitiateCallResult.Outcome.GLARE_MERGED, result.getOutcome());
        assertNotNull(result.getCallSession());
        assertEquals(bToA.getId(), result.getCallSession().getId());
        assertEquals(CallSessionStatus.ACTIVE, result.getCallSession().getStatus());
        assertEquals("deviceA", result.getCallSession().getReceiverDeviceId());

        // Ensure no duplicate rows created
        assertEquals(1, callSessionRepo.count());
    }

    @Test
    @DisplayName("2. Same-device outgoing block: initiating another call from same device returns OUTGOING_CALL_BLOCKED")
    void testSameDeviceOutgoingBlock() {
        // User A initiates call to B from deviceA
        InitiateCallResult call1 = callPolicyService.initiatePrivateCall(
                "userA", "deviceA", "userB", "offer1", "AUDIO");
        assertEquals(InitiateCallResult.Outcome.CREATED, call1.getOutcome());

        // User A tries to call C from the SAME deviceA
        InitiateCallResult call2 = callPolicyService.initiatePrivateCall(
                "userA", "deviceA", "userC", "offer2", "AUDIO");

        assertEquals(InitiateCallResult.Outcome.OUTGOING_CALL_BLOCKED, call2.getOutcome());
        assertEquals("OUTGOING_CALL_BLOCKED", call2.getBlockReason());
    }

    @Test
    @DisplayName("3. Cross-device takeover approve: approves new call from deviceB, ending old call on deviceA")
    void testCrossDeviceTakeoverApprove() {
        connectTwoDevices("userA");
        // User A initiates call from deviceA
        InitiateCallResult call1 = callPolicyService.initiatePrivateCall(
                "userA", "deviceA", "userB", "offer1", "AUDIO");
        assertEquals(InitiateCallResult.Outcome.CREATED, call1.getOutcome());
        String oldCallId = call1.getCallSession().getId();

        // User A initiates call from deviceB
        InitiateCallResult call2 = callPolicyService.initiatePrivateCall(
                "userA", "deviceB", "userC", "offer2", "AUDIO");

        assertEquals(InitiateCallResult.Outcome.TAKEOVER_PENDING, call2.getOutcome());
        assertNotNull(call2.getPendingTakeover());
        String requestId = call2.getPendingTakeover().getRequestId();

        // User A approves takeover on deviceA
        TakeoverApprovalResult approval = callPolicyService.approveTakeover(requestId, "userA", "deviceA");

        assertTrue(approval.isApproved());
        assertNotNull(approval.getNewCallId());
        assertFalse(approval.getEndedCalls().isEmpty());

        // Verify old call is ENDED with TAKEOVER reason
        CallSession oldSession = callSessionRepo.findById(oldCallId).orElseThrow();
        assertEquals(CallSessionStatus.ENDED, oldSession.getStatus());
        assertEquals(CallEndReason.TAKEOVER, oldSession.getEndReason());
    }

    @Test
    @DisplayName("4. Cross-device takeover deny: denial keeps old call ACTIVE/RINGING unchanged")
    void testCrossDeviceTakeoverDeny() {
        connectTwoDevices("userA");
        InitiateCallResult call1 = callPolicyService.initiatePrivateCall(
                "userA", "deviceA", "userB", "offer1", "AUDIO");
        String oldCallId = call1.getCallSession().getId();

        InitiateCallResult call2 = callPolicyService.initiatePrivateCall(
                "userA", "deviceB", "userC", "offer2", "AUDIO");
        String requestId = call2.getPendingTakeover().getRequestId();

        // User A denies takeover
        TakeoverApprovalResult denial = callPolicyService.denyTakeover(requestId, "userA", "deviceA");

        assertFalse(denial.isApproved());
        assertEquals("TAKEOVER_DENIED", denial.getReason());

        // Verify old call remains RINGING
        CallSession oldSession = callSessionRepo.findById(oldCallId).orElseThrow();
        assertEquals(CallSessionStatus.RINGING, oldSession.getStatus());
    }

    @Test
    @DisplayName("5. Cross-device takeover timeout: sweeper clears expired takeover and leaves old call unchanged")
    void testCrossDeviceTakeoverTimeout() throws InterruptedException {
        InitiateCallResult call1 = callPolicyService.initiatePrivateCall(
                "userA", "deviceA", "userB", "offer1", "AUDIO");
        String oldCallId = call1.getCallSession().getId();

        // Manually create takeover with past expiration
        PendingTakeover expiredTakeover = callPolicyService.createPendingTakeover(
                "userA", "deviceB", "deviceA", oldCallId, "PRIVATE", "PRIVATE", "AUDIO", "userC", "offer2");

        // Manually expire time
        expiredTakeover.setExpiresAtMillis(System.currentTimeMillis() - 1000);

        List<PendingTakeover> expiredList = callPolicyService.sweepExpiredTakeovers();
        assertFalse(expiredList.isEmpty());
        assertEquals(expiredTakeover.getRequestId(), expiredList.get(0).getRequestId());

        // Verify old call remains unchanged
        CallSession oldSession = callSessionRepo.findById(oldCallId).orElseThrow();
        assertEquals(CallSessionStatus.RINGING, oldSession.getStatus());
    }

    @Test
    @DisplayName("6. Private-to-group atomic end-and-accept: joining group call ends open private call")
    void testPrivateToGroupAtomicEndAndAccept() {
        User uA = userRepo.save(User.builder()
                .email("usera-policy@test.com").passwordHash("hash").username("userA").role(UserRole.USER).build());
        User uC = userRepo.save(User.builder()
                .email("userc-policy@test.com").passwordHash("hash").username("userC").role(UserRole.USER).build());
        Conversation groupConv = conversationRepo.save(Conversation.builder()
                .type(ConversationType.GROUP).name("TestGroup").status(ConversationStatus.ACCEPTED).build());
        conversationMemberRepo.save(ConversationMember.builder()
                .conversation(groupConv).user(uA).role(ConversationMemberRole.MEMBER).build());
        conversationMemberRepo.save(ConversationMember.builder()
                .conversation(groupConv).user(uC).role(ConversationMemberRole.OWNER).build());

        InitiateCallResult privateCall = callPolicyService.initiatePrivateCall(
                uA.getId(), "deviceA", "userB", "offer1", "AUDIO");
        String privateCallId = privateCall.getCallSession().getId();

        // Create group call session
        GroupCallSession groupSession = GroupCallSession.builder()
                .conversationId(groupConv.getId())
                .callerId(uC.getId())
                .status(CallSessionStatus.ACTIVE)
                .callType(CallType.AUDIO)
                .build();
        groupSession.getActiveParticipantIds().add(uC.getId());
        groupSession = groupCallSessionRepo.save(groupSession);

        // User A (active member) joins group call atomically
        JoinGroupCallResult joinResult = callPolicyService.joinGroupCallAtomic(
                groupSession.getId(), uA.getId(), "deviceA");

        assertNotNull(joinResult.getGroupCallSession());
        assertTrue(joinResult.getGroupCallSession().getActiveParticipantIds().contains(uA.getId()));
        assertFalse(joinResult.getEndedCalls().isEmpty());
        assertEquals(privateCallId, joinResult.getEndedCalls().get(0).getCallId());

        // Verify private call is ENDED
        CallSession privateSession = callSessionRepo.findById(privateCallId).orElseThrow();
        assertEquals(CallSessionStatus.ENDED, privateSession.getStatus());
    }

    @Test
    @DisplayName("7. Group-to-private atomic end-and-accept: accepting private call leaves open group call")
    void testGroupToPrivateAtomicEndAndAccept() {
        // User A in group call
        GroupCallSession groupSession = GroupCallSession.builder()
                .conversationId("conv1")
                .callerId("userA")
                .callerDeviceId("deviceA")
                .status(CallSessionStatus.ACTIVE)
                .callType(CallType.AUDIO)
                .build();
        groupSession.getActiveParticipantIds().add("userA");
        groupSession.getActiveParticipantDeviceIds().put("userA", "deviceA");
        groupSession = groupCallSessionRepo.save(groupSession);

        // Incoming private call to A from B
        CallSession incomingPrivate = CallSession.builder()
                .callerId("userB")
                .callerDeviceId("deviceB")
                .receiverId("userA")
                .sdpOffer("offerB")
                .status(CallSessionStatus.RINGING)
                .callType(CallType.AUDIO)
                .expiresAt(Instant.now().plusSeconds(45))
                .build();
        incomingPrivate = callSessionRepo.save(incomingPrivate);

        // User A accepts private call atomically
        AcceptCallResult acceptResult = callPolicyService.acceptPrivateCallAtomic(
                incomingPrivate.getId(), "userA", "deviceA");

        assertNotNull(acceptResult.getCallSession());
        assertEquals(CallSessionStatus.ACTIVE, acceptResult.getCallSession().getStatus());
        assertFalse(acceptResult.getEndedCalls().isEmpty());
        assertEquals("GROUP", acceptResult.getEndedCalls().get(0).getCallType());

        // Verify group call no longer has userA as active participant
        GroupCallSession updatedGroup = groupCallSessionRepo.findById(groupSession.getId()).orElseThrow();
        assertFalse(updatedGroup.getActiveParticipantIds().contains("userA"));
    }

    @Test
    @DisplayName("8. Duplicate end notification prevention: second call to end returns no notifications")
    void testDuplicateEndNotificationPrevention() {
        InitiateCallResult call = callPolicyService.initiatePrivateCall(
                "userA", "deviceA", "userB", "offer1", "AUDIO");
        String callId = call.getCallSession().getId();

        // First end call
        List<EndedCallNotification> firstEnd = callPolicyService.endOpenCallsForUserExcept("userA", null, CallEndReason.NORMAL);
        assertEquals(1, firstEnd.size());

        // Second end call for same user
        List<EndedCallNotification> secondEnd = callPolicyService.endOpenCallsForUserExcept("userA", null, CallEndReason.NORMAL);
        assertTrue(secondEnd.isEmpty());
    }

    @Test
    @DisplayName("9. Stale session cleanup: expireRingingCalls marks past ringing calls as MISSED")
    void testStaleSessionCleanup() {
        CallSession expired = CallSession.builder()
                .callerId("userA")
                .receiverId("userB")
                .status(CallSessionStatus.RINGING)
                .callType(CallType.AUDIO)
                .expiresAt(Instant.now().minusSeconds(5))
                .build();
        expired = callSessionRepo.save(expired);

        callSessionService.expireRingingCalls();

        CallSession checked = callSessionRepo.findById(expired.getId()).orElseThrow();
        assertEquals(CallSessionStatus.MISSED, checked.getStatus());
        assertEquals(CallEndReason.NO_ANSWER, checked.getEndReason());
    }

    // ── New tests for the call-drop / multi-device / race fixes ───────────────

    private CallSession ringing(String caller, String receiver) {
        return callSessionRepo.save(CallSession.builder()
                .callerId(caller)
                .callerDeviceId("dev-" + caller)
                .receiverId(receiver)
                .sdpOffer("offer-" + caller)
                .status(CallSessionStatus.RINGING)
                .callType(CallType.AUDIO)
                .expiresAt(Instant.now().plusSeconds(45))
                .build());
    }

    @Test
    @DisplayName("10. Accepting a call that is no longer RINGING must NOT end the user's current call")
    void testAcceptDeadCallDoesNotKillCurrentCall() {
        // userA is in an ACTIVE call with userC
        CallSession current = callSessionRepo.save(CallSession.builder()
                .callerId("userC").callerDeviceId("devC")
                .receiverId("userA").receiverDeviceId("devA")
                .status(CallSessionStatus.ACTIVE)
                .callType(CallType.AUDIO)
                .answeredAt(Instant.now())
                .expiresAt(Instant.now().plusSeconds(45))
                .build());

        // userB's call to userA was already cancelled / missed
        CallSession dead = ringing("userB", "userA");
        dead.setStatus(CallSessionStatus.MISSED);
        dead = callSessionRepo.save(dead);

        AcceptCallResult result = callPolicyService.acceptPrivateCallAtomic(dead.getId(), "userA", "devA");

        assertFalse(result.isAccepted());
        assertEquals("CALL_NO_LONGER_AVAILABLE", result.getRejectReason());
        assertTrue(result.getEndedCalls().isEmpty());

        CallSession stillActive = callSessionRepo.findById(current.getId()).orElseThrow();
        assertEquals(CallSessionStatus.ACTIVE, stillActive.getStatus());
    }

    @Test
    @DisplayName("11. Two devices answer the same call: first wins, second is refused as ALREADY_ANSWERED")
    void testSecondDeviceAcceptIsRefused() {
        CallSession call = ringing("userB", "userA");

        AcceptCallResult first = callPolicyService.acceptPrivateCallAtomic(call.getId(), "userA", "phone");
        AcceptCallResult second = callPolicyService.acceptPrivateCallAtomic(call.getId(), "userA", "tablet");

        assertTrue(first.isAccepted());
        assertFalse(second.isAccepted());
        assertEquals("ALREADY_ANSWERED", second.getRejectReason());

        CallSession stored = callSessionRepo.findById(call.getId()).orElseThrow();
        assertEquals(CallSessionStatus.ACTIVE, stored.getStatus());
        assertEquals("phone", stored.getReceiverDeviceId());
        assertNotNull(stored.getCallerHeartbeatAt());
        assertNotNull(stored.getReceiverHeartbeatAt());
    }

    @Test
    @DisplayName("12. Retry of the accept from the SAME device is idempotent")
    void testSameDeviceAcceptRetryIsIdempotent() {
        CallSession call = ringing("userB", "userA");

        assertTrue(callPolicyService.acceptPrivateCallAtomic(call.getId(), "userA", "phone").isAccepted());
        AcceptCallResult retry = callPolicyService.acceptPrivateCallAtomic(call.getId(), "userA", "phone");

        assertTrue(retry.isAccepted());
        assertTrue(retry.getEndedCalls().isEmpty());
    }

    @Test
    @DisplayName("13. Someone who is not the receiver cannot accept")
    void testAcceptByWrongUserIsRefused() {
        CallSession call = ringing("userB", "userA");

        AcceptCallResult result = callPolicyService.acceptPrivateCallAtomic(call.getId(), "userX", "devX");

        assertFalse(result.isAccepted());
        assertEquals("NOT_RECEIVER", result.getRejectReason());
        assertEquals(CallSessionStatus.RINGING, callSessionRepo.findById(call.getId()).orElseThrow().getStatus());
    }

    @Test
    @DisplayName("14. endPrivateCallIfOpen: second hang-up and non-participants return empty")
    void testEndPrivateCallIfOpenIsIdempotent() {
        CallSession call = ringing("userA", "userB");

        assertTrue(callPolicyService.endPrivateCallIfOpen(call.getId(), "userC").isEmpty());   // stranger
        assertTrue(callPolicyService.endPrivateCallIfOpen(call.getId(), "userA").isPresent()); // real end
        assertTrue(callPolicyService.endPrivateCallIfOpen(call.getId(), "userB").isEmpty());   // already closed
    }

    @Test
    @DisplayName("15. A late reject after the call was answered does not cancel the live call")
    void testLateRejectDoesNotCancelActiveCall() {
        CallSession call = ringing("userB", "userA");
        callPolicyService.acceptPrivateCallAtomic(call.getId(), "userA", "phone");

        assertTrue(callPolicyService.rejectPrivateCallIfRinging(call.getId(), "userA").isEmpty());
        assertEquals(CallSessionStatus.ACTIVE, callSessionRepo.findById(call.getId()).orElseThrow().getStatus());
    }

    @Test
    @DisplayName("16. Ghost ACTIVE call: stale heartbeat is ended as DISCONNECTED, fresh one is kept")
    void testStaleActiveCallIsEnded() {
        Instant now = Instant.now();

        CallSession ghost = callSessionRepo.save(CallSession.builder()
                .callerId("userA").receiverId("userB")
                .status(CallSessionStatus.ACTIVE).callType(CallType.AUDIO)
                .answeredAt(now.minusSeconds(5 * 60L))
                .callerHeartbeatAt(now)                       // caller alive...
                .receiverHeartbeatAt(now.minusSeconds(120))   // ...receiver silent
                .expiresAt(now.plusSeconds(45))
                .build());

        CallSession healthy = callSessionRepo.save(CallSession.builder()
                .callerId("userC").receiverId("userD")
                .status(CallSessionStatus.ACTIVE).callType(CallType.AUDIO)
                .answeredAt(now.minusSeconds(5 * 60L))
                .callerHeartbeatAt(now)
                .receiverHeartbeatAt(now)
                .expiresAt(now.plusSeconds(45))
                .build());

        List<CallSession> ended = callPolicyService.endStaleActiveCalls(now.minusSeconds(30));

        assertEquals(1, ended.size());
        assertEquals(ghost.getId(), ended.get(0).getId());

        CallSession g = callSessionRepo.findById(ghost.getId()).orElseThrow();
        assertEquals(CallSessionStatus.ENDED, g.getStatus());
        assertEquals(CallEndReason.DISCONNECTED, g.getEndReason());
        assertEquals(CallSessionStatus.ACTIVE, callSessionRepo.findById(healthy.getId()).orElseThrow().getStatus());

        // users are free again
        assertTrue(callPolicyService.findUserActiveOrRingingCall("userA").isEmpty());
        assertTrue(callPolicyService.findUserActiveOrRingingCall("userB").isEmpty());
    }

    @Test
    @DisplayName("17. recordHeartbeat: true for a participant of an ACTIVE call, false otherwise")
    void testRecordHeartbeat() {
        CallSession call = ringing("userB", "userA");
        assertFalse(callPolicyService.recordHeartbeat(call.getId(), "userA")); // still RINGING

        callPolicyService.acceptPrivateCallAtomic(call.getId(), "userA", "phone");
        assertTrue(callPolicyService.recordHeartbeat(call.getId(), "userA"));
        assertTrue(callPolicyService.recordHeartbeat(call.getId(), "userB"));
        assertFalse(callPolicyService.recordHeartbeat(call.getId(), "userStranger"));

        callPolicyService.endPrivateCallIfOpen(call.getId(), "userA");
        assertFalse(callPolicyService.recordHeartbeat(call.getId(), "userA")); // ended
    }

    @Test
    @DisplayName("18. An expired-but-unswept RINGING call does not make the user busy, and is not glare-merged")
    void testExpiredRingingDoesNotBlock() {
        CallSession expired = callSessionRepo.save(CallSession.builder()
                .callerId("userB").callerDeviceId("devB")
                .receiverId("userA")
                .sdpOffer("old")
                .status(CallSessionStatus.RINGING)
                .callType(CallType.AUDIO)
                .expiresAt(Instant.now().minusSeconds(5))
                .build());

        // A calls B: must create a NEW ringing call, not merge into B's dead one.
        InitiateCallResult result = callPolicyService.initiatePrivateCall(
                "userA", "devA", "userB", "offerA", "AUDIO");

        assertEquals(InitiateCallResult.Outcome.CREATED, result.getOutcome());
        assertNotEquals(expired.getId(), result.getCallSession().getId());
    }

    @Test
    @DisplayName("19. expireRingingCalls returns exactly the calls it expired")
    void testExpireRingingReturnsExpiredCalls() {
        CallSession expired = callSessionRepo.save(CallSession.builder()
                .callerId("userA").receiverId("userB")
                .status(CallSessionStatus.RINGING).callType(CallType.AUDIO)
                .expiresAt(Instant.now().minusSeconds(5))
                .build());
        CallSession fresh = ringing("userC", "userD");

        List<CallSession> result = callSessionService.expireRingingCalls();

        assertEquals(1, result.size());
        assertEquals(expired.getId(), result.get(0).getId());
        assertEquals(CallSessionStatus.RINGING, callSessionRepo.findById(fresh.getId()).orElseThrow().getStatus());
    }

    @Test
    @DisplayName("20. A takeover request can be claimed only once (deny after approve is refused)")
    void testTakeoverClaimedOnlyOnce() {
        connectTwoDevices("userA");
        callPolicyService.initiatePrivateCall("userA", "deviceA", "userB", "offer1", "AUDIO");
        InitiateCallResult second = callPolicyService.initiatePrivateCall(
                "userA", "deviceB", "userC", "offer2", "AUDIO");
        String requestId = second.getPendingTakeover().getRequestId();

        assertTrue(callPolicyService.approveTakeover(requestId, "userA", "deviceA").isApproved());

        TakeoverApprovalResult late = callPolicyService.denyTakeover(requestId, "userA", "deviceA");
        assertFalse(late.isApproved());
        assertEquals("TAKEOVER_NOT_FOUND_OR_EXPIRED", late.getReason());
    }

    @Test
    @DisplayName("21. Hang-up with an unknown session id (old client: conversationId) falls back to the peer's open call")
    void testEndByPeerFallbackForUnknownSessionId() {
        CallSession call = ringing("userA", "userB");

        // caller cancels using the conversationId instead of the real session id
        Optional<CallSession> ended = callPolicyService.endPrivateCallIfOpenOrByPeer("conv-123", "userA", "userB");

        assertTrue(ended.isPresent());
        assertEquals(call.getId(), ended.get().getId());
        assertEquals(CallSessionStatus.ENDED, callSessionRepo.findById(call.getId()).orElseThrow().getStatus());

        // a KNOWN but already-closed id must NOT fall back and close some other call
        CallSession other = ringing("userA", "userB");
        assertTrue(callPolicyService.endPrivateCallIfOpenOrByPeer(call.getId(), "userA", "userB").isEmpty());
        assertEquals(CallSessionStatus.RINGING, callSessionRepo.findById(other.getId()).orElseThrow().getStatus());
    }

    @Test
    @DisplayName("22. Call held by a device that is gone: no takeover request, stale call is ended and the new call is created")
    void testStaleCallOnDisconnectedDeviceIsAutoEnded() {
        CallSession stale = callSessionRepo.save(CallSession.builder()
                .callerId("userA").callerDeviceId("old-device")
                .receiverId("userB")
                .status(CallSessionStatus.ACTIVE).callType(CallType.AUDIO)
                .answeredAt(Instant.now().minusSeconds(2 * 60 * 60L))
                .expiresAt(Instant.now().plusSeconds(45))
                .build());

        // only ONE live session for userA: the one placing the new call
        presenceService.onConnect("userA", "ws-1");

        InitiateCallResult result = callPolicyService.initiatePrivateCall(
                "userA", "new-device", "userC", "offer", "AUDIO");

        assertEquals(InitiateCallResult.Outcome.CREATED, result.getOutcome());
        assertNull(result.getPendingTakeover());
        assertEquals(1, result.getEndedCalls().size());
        assertEquals(stale.getId(), result.getEndedCalls().get(0).getCallId());
        assertEquals("userB", result.getEndedCalls().get(0).getPeerUserId());

        CallSession old = callSessionRepo.findById(stale.getId()).orElseThrow();
        assertEquals(CallSessionStatus.ENDED, old.getStatus());
        assertEquals(CallEndReason.DISCONNECTED, old.getEndReason());
    }

    @Test
    @DisplayName("23. Two live devices: takeover is still requested (no auto-end)")
    void testTakeoverStillAskedWhenOtherDeviceIsLive() {
        connectTwoDevices("userA");
        callPolicyService.initiatePrivateCall("userA", "deviceA", "userB", "offer1", "AUDIO");

        InitiateCallResult result = callPolicyService.initiatePrivateCall(
                "userA", "deviceB", "userC", "offer2", "AUDIO");

        assertEquals(InitiateCallResult.Outcome.TAKEOVER_PENDING, result.getOutcome());
    }

    @Test
    @DisplayName("24. B5: non-member cannot initiate or join a group call via CallPolicyService")
    void testNonMemberRejectedFromInitiateAndJoinGroupCall() {
        User member = userRepo.save(User.builder()
                .email("grp-mem@test.com").passwordHash("hash").username("GrpMem").role(UserRole.USER).build());
        User outsider = userRepo.save(User.builder()
                .email("grp-out@test.com").passwordHash("hash").username("GrpOut").role(UserRole.USER).build());
        Conversation groupConv = conversationRepo.save(Conversation.builder()
                .type(ConversationType.GROUP).name("MembersOnly").status(ConversationStatus.ACCEPTED).build());
        conversationMemberRepo.save(ConversationMember.builder()
                .conversation(groupConv).user(member).role(ConversationMemberRole.OWNER).build());

        assertThrows(UnauthorizedException.class, () ->
                callPolicyService.initiateGroupCall(groupConv.getId(), outsider.getId(), "devOut", "AUDIO"));

        GroupCallSession live = callPolicyService.initiateGroupCall(
                groupConv.getId(), member.getId(), "devMem", "AUDIO").getGroupCallSession();
        assertNotNull(live);

        // Outsider also holds an unrelated private call; failed join must NOT terminate outsider's own call
        InitiateCallResult outsiderPrivate = callPolicyService.initiatePrivateCall(
                outsider.getId(), "devOut", "userD", "offer", "AUDIO");

        assertThrows(UnauthorizedException.class, () ->
                callPolicyService.joinGroupCallAtomic(live.getId(), outsider.getId(), "devOut"));

        assertEquals(CallSessionStatus.RINGING,
                callSessionRepo.findById(outsiderPrivate.getCallSession().getId()).orElseThrow().getStatus());
    }
}