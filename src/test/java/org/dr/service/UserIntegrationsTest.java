package org.dr.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.dr.dto.integration.*;
import org.dr.exception.UnauthorizedException;
import org.dr.model.Bot;
import org.dr.model.User;
import org.dr.model.UserCodeBridge;
import org.dr.model.UserGitHubConnection;
import org.dr.repository.UserCodeBridgeRepository;
import org.dr.repository.UserGitHubConnectionRepository;
import org.dr.service.integration.CodeBridgeService;
import org.dr.service.integration.GitHubIntegrationService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

@DataJpaTest(properties = {
        "spring.flyway.enabled=false",
        "spring.jpa.hibernate.ddl-auto=create-drop"
})
class UserIntegrationsTest {

    @Autowired private UserGitHubConnectionRepository gitHubRepo;
    @Autowired private UserCodeBridgeRepository bridgeRepo;

    @Test
    @DisplayName("CodeBridge pairs CLI with user, relays command to poll, and returns CLI result to official bot")
    void codeBridgePairingAndExecRoundTrip() throws Exception {
        CodeBridgeService service = new CodeBridgeService(bridgeRepo);
        Bot officialBot = Bot.builder().id("bot-1").isOfficial(true).build();
        Bot regularBot = Bot.builder().id("bot-2").isOfficial(false).build();

        // 1. CLI initializes pairing
        CodeBridgeInitResponse init = service.initPairing(
                new CodeBridgeInitRequest("Daro-PC", "chat-love-in"));
        assertThat(init.bridgeId()).isNotBlank();
        assertThat(init.pairingCode()).hasSize(6);
        assertThat(init.bridgeToken()).startsWith(CodeBridgeService.BRIDGE_TOKEN_PREFIX);

        // 2. Non-official bot cannot pair or execute
        assertThatThrownBy(() -> service.pairFromBot(regularBot, "user-1", init.pairingCode()))
                .isInstanceOf(UnauthorizedException.class);

        // 3. Official bot pairs code for user-1
        CodeBridgeStatusResponse paired = service.pairFromBot(officialBot, "user-1", init.pairingCode());
        assertThat(paired.status()).isEqualTo(UserCodeBridge.BridgeStatus.ACTIVE.name());
        assertThat(paired.workspaceName()).isEqualTo("chat-love-in");

        // 4. Bot executes read_file asynchronously while CLI polls & submits result
        CompletableFuture<Map<String, Object>> botExecFuture = CompletableFuture.supplyAsync(() ->
                service.executeBotCommand(officialBot, "user-1",
                        new CodeBridgeExecRequest(null, "read_file", "README.md", null, null, null)));

        List<CodeBridgeService.QueuedCommand> polled = service.pollForCommands(init.bridgeToken(), 5);
        assertThat(polled).hasSize(1);
        CodeBridgeService.QueuedCommand cmd = polled.get(0);
        assertThat(cmd.action()).isEqualTo("read_file");
        assertThat(cmd.path()).isEqualTo("README.md");

        service.submitCommandResult(init.bridgeToken(), cmd.commandId(),
                new CodeBridgeCommandResultRequest(true, "# ChatInLove", null));

        Map<String, Object> execResult = botExecFuture.get();
        assertThat(execResult.get("ok")).isEqualTo(true);
        assertThat(execResult.get("output")).isEqualTo("# ChatInLove");
    }

    @Test
    @DisplayName("GitHubIntegrationService restricts bot API to official bots and proxies repo listing")
    void gitHubIntegrationOfficialBotAndRepoListing() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer mockServer = MockRestServiceServer.bindTo(builder).build();
        GitHubIntegrationService service = new GitHubIntegrationService(
                gitHubRepo, builder.build(), new ObjectMapper());

        gitHubRepo.save(UserGitHubConnection.builder()
                .userId("user-gh-1")
                .githubUserId(42L)
                .githubUsername("heang-daro")
                .accessToken("gho_test_secret_token")
                .scopes("repo,read:user")
                .build());

        Bot regularBot = Bot.builder().id("b-reg").isOfficial(false).build();
        Bot officialBot = Bot.builder().id("b-off").isOfficial(true).build();

        assertThatThrownBy(() -> service.listUserRepos(regularBot, "user-gh-1", 1, 10))
                .isInstanceOf(UnauthorizedException.class);

        mockServer.expect(requestTo("https://api.github.com/user/repos?sort=updated&affiliation=owner,collaborator,organization_member&page=1&per_page=10"))
                .andExpect(method(HttpMethod.GET))
                .andExpect(header("Authorization", "Bearer gho_test_secret_token"))
                .andRespond(withSuccess(
                        "[{\"id\":1,\"name\":\"ChatInLove\",\"full_name\":\"Heang-Daro/ChatInLove\",\"private\":false,\"default_branch\":\"main\",\"owner\":{\"login\":\"Heang-Daro\"}}]",
                        MediaType.APPLICATION_JSON));

        List<Map<String, Object>> repos = service.listUserRepos(officialBot, "user-gh-1", 1, 10);
        assertThat(repos).hasSize(1);
        assertThat(repos.get(0).get("fullName")).isEqualTo("Heang-Daro/ChatInLove");
        mockServer.verify();
    }
}
