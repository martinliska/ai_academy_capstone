package com.fabricassistant.ai;

import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.MessageType;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.DefaultUsage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A chat model that answers from a script, so the VLM and LLM-parser paths run through Spring AI's
 * real prompt building and structured-output parsing without a provider. Vision calls are keyed
 * by the SKU in the mill metadata, query-parser calls by the user's query. Unscripted vision calls
 * return all-null attributes (the model "can't tell"), unscripted queries fail like a provider error.
 */
public class ScriptedChatModel implements ChatModel {

    public static final String MODEL = "scripted-vlm-1";
    private static final Pattern SKU = Pattern.compile("sku=([A-Z]+-\\d+)");
    static final String NOTHING_SEEN = """
            {"visualBaseColor": null, "rawColorLabel": null, "visualAccentColors": null, "patternType": null,
             "weaveTexture": null, "visualSummary": null}""";

    /** SKU -> JSON reply, or an error message prefixed with "!" to simulate a failed call. */
    public final Map<String, String> vision = new ConcurrentHashMap<>();
    /** Start of the user query -> JSON reply ("!" prefix: fail). */
    public final Map<String, String> queries = new ConcurrentHashMap<>();
    /** Replies of the search agent, in order: a tool call or a closing text ("!" prefix: fail). */
    public final java.util.Queue<AssistantMessage> agent = new java.util.concurrent.ConcurrentLinkedQueue<>();
    /** Every prompt the search agent sent, to check what the tools reported back. */
    public final List<Prompt> agentPrompts = new java.util.concurrent.CopyOnWriteArrayList<>();
    public final AtomicInteger visionCalls = new AtomicInteger();
    public final AtomicInteger visionCallsWithImage = new AtomicInteger();

    @Override
    public ChatResponse call(Prompt prompt) {
        String system = prompt.getInstructions().stream().filter(m -> m.getMessageType() == MessageType.SYSTEM)
                .map(Message::getText).findFirst().orElse("");
        UserMessage user = prompt.getUserMessage();
        String reply;
        if (system.contains("search agent of a fabric catalogue")) {
            agentPrompts.add(prompt);
            AssistantMessage next = agent.poll();
            if (next == null) throw new IllegalStateException("provider error: no agent script");
            if (next.getText() != null && next.getText().startsWith("!")) {
                throw new IllegalStateException("provider error: " + next.getText().substring(1));
            }
            return new ChatResponse(List.of(new Generation(next)),
                    ChatResponseMetadata.builder().model(MODEL).usage(new DefaultUsage(200, 20)).build());
        }
        if (system.contains("textile analyst")) {
            visionCalls.incrementAndGet();
            if (!user.getMedia().isEmpty()) visionCallsWithImage.incrementAndGet();
            Matcher m = SKU.matcher(user.getText());
            reply = m.find() ? vision.getOrDefault(m.group(1), NOTHING_SEEN) : NOTHING_SEEN;
        } else {
            // Spring AI appends JSON format instructions after the query; match on the query itself.
            reply = queries.entrySet().stream().filter(e -> user.getText().startsWith(e.getKey()))
                    .map(Map.Entry::getValue).findFirst().orElse("!no scripted answer");
        }
        if (reply.startsWith("!")) throw new IllegalStateException("provider error: " + reply.substring(1));
        return new ChatResponse(List.of(new Generation(new AssistantMessage(reply))),
                ChatResponseMetadata.builder().model(MODEL).usage(new DefaultUsage(120, 30)).build());
    }

    /** An agent reply that calls one tool. */
    public static AssistantMessage toolCall(String tool, String argumentsJson) {
        return AssistantMessage.builder().content("")
                .toolCalls(List.of(new AssistantMessage.ToolCall("call-" + tool, "function", tool, argumentsJson))).build();
    }

    @Override
    public ChatOptions getDefaultOptions() {
        return ChatOptions.builder().model(MODEL).build();
    }
}
