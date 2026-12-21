package com.vaultwars.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * LLMs often wrap JSON in ```json fences or add chatter around it. This pulls out the first
 * {...} object so our agent loops stay robust. Callers still validate every field in Java:
 * the model's output is never trusted.
 */
public final class JsonExtractor {

    private JsonExtractor() {
    }

    /** Returns the first JSON object found in the text, or null if there is none / it is invalid. */
    public static JsonNode firstObject(ObjectMapper mapper, String text) {
        if (text == null) {
            return null;
        }
        String cleaned = text.replace("```json", "").replace("```", "");
        int start = cleaned.indexOf('{');
        int end = cleaned.lastIndexOf('}');
        if (start < 0 || end <= start) {
            return null;
        }
        try {
            JsonNode node = mapper.readTree(cleaned.substring(start, end + 1));
            return node != null && node.isObject() ? node : null;
        } catch (Exception e) {
            return null;
        }
    }
}
