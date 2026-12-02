package org.dr.service;

import org.dr.dto.response.*;
import org.dr.model.CallSession;
import org.dr.model.GroupCallSession;
import org.dr.model.enums.CallEndReason;
import org.dr.model.enums.CallSessionStatus;
import org.dr.model.enums.CallType;
import org.dr.repository.CallSessionRepository;
import org.dr.repository.GroupCallSessionRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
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

    @BeforeEach
    void setUp() {
        callSessionRepo.deleteAll();
        groupCallSessionRepo.deleteAll();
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
                .expiresAt(LocalDateTime.now(ZoneOffset.UTC).plusSeconds(45))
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
        InitiateCallResult privateCall = callPolicyService.initiatePrivateCall(
                "userA", "deviceA", "userB", "offer1", "AUDIO");
        String privateCallId = privateCall.getCallSession().getId();

        // Create group call session
        GroupCallSession groupSession = GroupCallSession.builder()
                .conversationId("conv1")
                .callerId("userC")
                .status(CallSessionStatus.ACTIVE)
                .callType(CallType.AUDIO)
                .build();
        groupSession.getActiveParticipantIds().add("userC");
        groupSession = groupCallSessionRepo.save(groupSession);

        // User A joins group call atomically
        JoinGroupCallResult joinResult = callPolicyService.joinGroupCallAtomic(
                groupSession.getId(), "userA", "deviceA");

        assertNotNull(joinResult.getGroupCallSession());
        assertTrue(joinResult.getGroupCallSession().getActiveParticipantIds().contains("userA"));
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
                .expiresAt(LocalDateTime.now(ZoneOffset.UTC).plusSeconds(45))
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
                .expiresAt(LocalDateTime.now(ZoneOffset.UTC).minusSeconds(5))
                .build();
        expired = callSessionRepo.save(expired);

        callSessionService.expireRingingCalls();

        CallSession checked = callSessionRepo.findById(expired.getId()).orElseThrow();
        assertEquals(CallSessionStatus.MISSED, checked.getStatus());
        assertEquals(CallEndReason.NO_ANSWER, checked.getEndReason());
    }
}
