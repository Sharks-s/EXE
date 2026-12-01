package com.exe101.exe.service;

import com.exe101.exe.config.AiCloudProperties;
import com.exe101.exe.model.entity.AiLog;
import com.exe101.exe.model.enums.AiCallStatus;
import com.exe101.exe.repository.AiLogRepository;
import com.exe101.exe.service.result.AiCallResult;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class AiCloudServiceTest {

    @Mock
    private AiLogRepository aiLogRepository;

    private HttpServer server;
    private int port;
    private final List<RecordedRequest> recordedRequests = new ArrayList<>();

    private record RecordedRequest(String authHeader, String body) {}

    @BeforeEach
    void setUp() throws IOException {
        recordedRequests.clear();
        AtomicLong idSeq = new AtomicLong(1);
        lenient().when(aiLogRepository.save(any(AiLog.class))).thenAnswer(invocation -> {
            AiLog log = invocation.getArgument(0);
            if (log.getId() == null) {
                log.setId(idSeq.getAndIncrement());
            }
            return log;
        });

        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        port = server.getAddress().getPort();
        server.start();
    }

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void requestAiSpeechWithLog_fallsBackToBackupKeyAndOpenRouterFreeModel_whenPrimaryKeyFails() {
        server.createContext("/chat/completions", exchange -> {
            String auth = exchange.getRequestHeaders().getFirst("Authorization");
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            recordedRequests.add(new RecordedRequest(auth, body));

            if ("Bearer primary-key".equals(auth)) {
                byte[] err = "{\"error\":\"rate limit\"}".getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(429, err.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(err);
                }
                return;
            }

            byte[] ok = """
                    {
                      "choices": [
                        { "message": { "role": "assistant", "content": "Backup response" }, "finish_reason": "stop" }
                      ],
                      "usage": { "prompt_tokens": 10, "completion_tokens": 5, "total_tokens": 15 }
                    }
                    """.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, ok.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(ok);
            }
        });

        AiCloudProperties props = new AiCloudProperties();
        props.setBaseUrl("http://127.0.0.1:" + port);
        props.setApiKey("primary-key");
        props.setBackupApiKey("backup-key");
        props.setModel("google/gemini-3-flash-preview");
        props.setBackupModel("openrouter/free");
        props.setMaxTokens(300);

        AiCloudService service = new AiCloudService(props, aiLogRepository);
        AiCallResult result = service.requestAiSpeechWithLog("AI_TEST", "TEST", "sys", "user");

        assertEquals("Backup response", result.content());
        assertEquals(2L, result.logId());
        assertTrue(recordedRequests.stream().anyMatch(r ->
                "Bearer primary-key".equals(r.authHeader())
                        && r.body().contains("\"model\":\"google/gemini-3-flash-preview\"")));
        assertTrue(recordedRequests.stream().anyMatch(r ->
                "Bearer backup-key".equals(r.authHeader())
                        && r.body().contains("\"model\":\"openrouter/free\"")));

        ArgumentCaptor<AiLog> logCaptor = ArgumentCaptor.forClass(AiLog.class);
        verify(aiLogRepository, times(2)).save(logCaptor.capture());
        List<AiLog> logs = logCaptor.getAllValues();
        assertEquals(AiCallStatus.FAILED, logs.get(0).getStatus());
        assertEquals("google/gemini-3-flash-preview", logs.get(0).getModel());
        assertEquals(AiCallStatus.SUCCESS, logs.get(1).getStatus());
        assertEquals("openrouter/free", logs.get(1).getModel());
    }

    @Test
    void requestAiSpeechWithLog_usesPrimaryKeyOnly_whenPrimarySucceeds() {
        server.createContext("/chat/completions", exchange -> {
            String auth = exchange.getRequestHeaders().getFirst("Authorization");
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            recordedRequests.add(new RecordedRequest(auth, body));

            byte[] ok = """
                    {
                      "choices": [
                        { "message": { "role": "assistant", "content": "Primary response" }, "finish_reason": "stop" }
                      ]
                    }
                    """.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, ok.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(ok);
            }
        });

        AiCloudProperties props = new AiCloudProperties();
        props.setBaseUrl("http://127.0.0.1:" + port);
        props.setApiKey("primary-key");
        props.setBackupApiKey("backup-key");
        props.setModel("google/gemini-3-flash-preview");
        props.setBackupModel("openrouter/free");
        props.setMaxTokens(300);

        AiCloudService service = new AiCloudService(props, aiLogRepository);
        AiCallResult result = service.requestAiSpeechWithLog("AI_TEST", "TEST", "sys", "user");

        assertEquals("Primary response", result.content());
        assertEquals(1, recordedRequests.size());
        assertEquals("Bearer primary-key", recordedRequests.get(0).authHeader());
    }
}

