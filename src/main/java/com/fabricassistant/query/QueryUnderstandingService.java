package com.fabricassistant.query;

import com.fabricassistant.ai.AiCallGuard;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

/**
 * Chooses the LLM parser when a chat model is configured, falling back to the deterministic
 * parser on any failure (NFR-2: search must keep working when the LLM is down).
 */
@Service
public class QueryUnderstandingService {

    private static final Logger log = LoggerFactory.getLogger(QueryUnderstandingService.class);

    private final LlmQueryParser llm;

    public QueryUnderstandingService(ObjectProvider<ChatModel> chatModel, AiCallGuard guard) {
        ChatModel m = chatModel.getIfAvailable();
        ChatClient.Builder b = m == null ? null : ChatClient.builder(m);
        this.llm = b == null ? null : new LlmQueryParser(b.build(), guard);
    }

    public enum Parser { LLM, RULES }

    public record ParsedQuery(FabricQueryCriteria criteria, Parser parser, Long llmTokens, String fallbackReason) {
    }

    /** A query that is only SKU codes ("AUR-1013", "AUR-1013 HF-2001"): nothing for a model to interpret. */
    private static final java.util.regex.Pattern ONLY_SKUS = java.util.regex.Pattern.compile(
            "\\s*(?:(?=[\\w-]*\\d)(?=[\\w-]*[A-Za-z])[A-Za-z0-9]+(?:[-_.][A-Za-z0-9]+)+[\\s,;]*)+");

    public ParsedQuery parse(String query) {
        if (llm != null && !ONLY_SKUS.matcher(query).matches()) {
            try {
                LlmQueryParser.Result r = llm.parse(query);
                return new ParsedQuery(r.criteria(), Parser.LLM, r.totalTokens(), null);
            } catch (RuntimeException e) {
                log.warn("LLM query parsing failed, falling back to rule-based parser: {}", e.getMessage());
                return new ParsedQuery(RuleBasedQueryParser.parse(query), Parser.RULES, null, e.getMessage());
            }
        }
        return new ParsedQuery(RuleBasedQueryParser.parse(query), Parser.RULES, null, null);
    }
}
