package com.fabricassistant.agent;

import com.fabricassistant.ai.AiCallGuard;
import com.fabricassistant.config.FabricProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Reasoning &amp; reflection with tool calling. When the first (strict) search returns too few exact
 * matches, the LLM reads the verification report, decides which constraint matters least, and calls
 * {@link SearchAgentTools#relaxConstraint} to loosen it and search again. It sees each observation,
 * can review the results, and stops when the list is good enough or when loosening more would betray
 * the request. Its final message explains what it gave up and why.
 *
 * <p>The loop is driven here, not inside the model client, so that it is bounded
 * ({@code fabric.agent.max-steps}), every step is recorded in the response, and each model call goes
 * through {@link AiCallGuard}. Any failure returns {@link Outcome#failed}, and the caller falls back to
 * the deterministic relaxation tiers.
 */
@Component
public class SearchAgent {

    private static final Logger log = LoggerFactory.getLogger(SearchAgent.class);

    static final String SYSTEM = """
            You are the search agent of a fabric catalogue used by tailors. A first search applied every
            constraint of the tailor's request as a hard filter and found too few exact matches. Your job is
            to decide which constraints to loosen so the tailor still gets useful near matches.

            Every result is verified against the ORIGINAL request: EXACT means it meets all of it, PARTIAL
            results carry caveats saying what they miss. Loosening never makes a fabric EXACT; it lets near
            matches in.

            How to work:
            1. Read the report. Think about which constraints the tailor stated (explicit) and which were
               only inferred (for example a weight range inferred from the garment).
            2. Call preview_relaxations to see what each possible step would bring. A step that would add
               nothing is a wasted step.
            3. Loosen ONE constraint per call with relax_constraint. Prefer the step that brings useful near
               matches while giving up least: inferred before explicit, small steps (FIBER_PERCENTAGE,
               WEIGHT_WIDEN) before large ones (FIBER_PRESENCE, WEIGHT_REMOVE). Never loosen what the tailor
               insisted on ("100%", "must").
            4. Look at what the search returned. If the new near matches are poor, preview again, loosen
               something else, or stop.
            5. Stop when the list is good enough, when the report says it is full, or when the only
               options left would ignore what the tailor asked for. Showing the tailor nothing at all is
               rarely right.
            When you stop, answer in one or two plain sentences for the tailor: what you loosened and why,
            or why you loosened nothing. Do not list fabrics.
            """;

    private final ChatModel model;
    private final AiCallGuard guard;
    private final boolean enabled;
    private final int maxSteps;

    public SearchAgent(ObjectProvider<ChatModel> chatModel, AiCallGuard guard, FabricProperties props) {
        this.model = chatModel.getIfAvailable();
        this.guard = guard;
        this.enabled = props.agent().enabled() && model != null;
        this.maxSteps = Math.max(1, props.agent().maxSteps());
    }

    public boolean isEnabled() {
        return enabled;
    }

    /** One tool call the agent made, with what it was told back. */
    public record Step(int step, String tool, String arguments, String observation) {
    }

    /**
     * @param completed  false when the agent failed and the caller should fall back to fixed relaxation
     * @param stopReason AGENT_DONE (the model stopped), RESULTS_FULL, STEP_BUDGET, or FAILED
     */
    public record Outcome(boolean completed, String stopReason, List<Step> steps, List<String> relaxations,
                          String conclusion, Long tokens, String failure) {

        static Outcome failed(List<Step> steps, List<String> relaxations, Long tokens, String failure) {
            return new Outcome(false, "FAILED", steps, relaxations, null, tokens, failure);
        }
    }

    public Outcome run(SearchAgentTools tools) {
        List<Step> steps = new ArrayList<>();
        long tokens = 0;
        try {
            Map<String, ToolCallback> byName = new LinkedHashMap<>();
            Arrays.stream(ToolCallbacks.from(tools)).forEach(cb -> byName.put(cb.getToolDefinition().name(), cb));
            ChatOptions options = toolOptions(List.copyOf(byName.values()));

            List<Message> messages = new ArrayList<>();
            messages.add(new SystemMessage(SYSTEM));
            messages.add(new UserMessage(tools.openingReport()));

            for (int turn = 1; turn <= maxSteps + 1; turn++) {
                Prompt prompt = new Prompt(List.copyOf(messages), options);
                ChatResponse response = guard.call("search-agent", () -> model.call(prompt));
                if (response == null || response.getResult() == null) throw new IllegalStateException("agent returned nothing");
                tokens += usage(response);
                AssistantMessage out = response.getResult().getOutput();
                messages.add(out);

                if (!out.hasToolCalls()) {
                    String text = out.getText() == null ? "" : out.getText().trim();
                    return new Outcome(true, "AGENT_DONE", steps, tools.applied(), text.isEmpty() ? null : text, tokens, null);
                }
                if (turn > maxSteps) break; // budget spent: do not run the extra calls the model asked for

                List<ToolResponseMessage.ToolResponse> responses = new ArrayList<>();
                for (AssistantMessage.ToolCall call : out.getToolCalls()) {
                    ToolCallback cb = byName.get(call.name());
                    String observation;
                    try {
                        observation = cb == null ? "Unknown tool '" + call.name() + "'. Available: " + byName.keySet()
                                : unquote(cb.call(call.arguments()));
                    } catch (RuntimeException e) {
                        observation = "Tool failed: " + e.getMessage();
                    }
                    steps.add(new Step(steps.size() + 1, call.name(), call.arguments(), observation));
                    log.info("Agent step {}: {}({}) -> {}", steps.size(), call.name(), call.arguments(),
                            observation.lines().findFirst().orElse(""));
                    responses.add(new ToolResponseMessage.ToolResponse(call.id(), call.name(), observation));
                }
                messages.add(ToolResponseMessage.builder().responses(responses).build());
                if (tools.isFull()) return close("RESULTS_FULL", messages, steps, tools, tokens);
            }
            return close("STEP_BUDGET", messages, steps, tools, tokens);
        } catch (RuntimeException e) {
            log.warn("Search agent failed after {} steps, falling back to fixed relaxation: {}", steps.size(), e.getMessage());
            return Outcome.failed(steps, tools.applied(), tokens, e.getMessage());
        }
    }

    /**
     * The loop was stopped by code (list full, or step budget spent): one last turn without tools asks the
     * model to explain what it did. If that fails, a generated sentence is used.
     */
    private Outcome close(String reason, List<Message> messages, List<Step> steps, SearchAgentTools tools, long tokens) {
        messages.add(new UserMessage((reason.equals("RESULTS_FULL") ? "The result list is full." : "Your step budget is spent.")
                + " Do not call any more tools. In one or two plain sentences for the tailor, say what you loosened and why."));
        String conclusion = null;
        try {
            Prompt prompt = new Prompt(List.copyOf(messages), model.getOptions());
            ChatResponse response = guard.call("search-agent", () -> model.call(prompt));
            if (response != null && response.getResult() != null) {
                tokens += usage(response);
                AssistantMessage out = response.getResult().getOutput();
                if (!out.hasToolCalls() && out.getText() != null && !out.getText().isBlank()) conclusion = out.getText().trim();
            }
        } catch (RuntimeException e) {
            log.debug("Agent closing turn failed: {}", e.getMessage());
        }
        return new Outcome(true, reason, steps, tools.applied(),
                conclusion != null ? conclusion : tools.defaultConclusion(), tokens, null);
    }

    /** The model's own options (model name, temperature, think=false) plus the tool definitions. */
    private ChatOptions toolOptions(List<ToolCallback> callbacks) {
        ChatOptions defaults = model.getOptions();
        ChatOptions.Builder<?> b = defaults == null ? null : defaults.mutate();
        if (b instanceof ToolCallingChatOptions.Builder<?> tb) {
            tb.toolCallbacks(callbacks);
            return tb.build();
        }
        return ToolCallingChatOptions.builder().model(defaults == null ? null : defaults.getModel())
                .toolCallbacks(callbacks).build();
    }

    private static long usage(ChatResponse r) {
        if (r.getMetadata() == null || r.getMetadata().getUsage() == null) return 0;
        Integer total = r.getMetadata().getUsage().getTotalTokens();
        return total == null ? 0 : total;
    }

    /** Spring AI serialises a String tool result as a JSON string; the model and the trace read it better raw. */
    static String unquote(String s) {
        if (s == null || s.length() < 2 || s.charAt(0) != '"' || s.charAt(s.length() - 1) != '"') return s;
        return s.substring(1, s.length() - 1).replace("\\n", "\n").replace("\\\"", "\"").replace("\\\\", "\\");
    }
}
