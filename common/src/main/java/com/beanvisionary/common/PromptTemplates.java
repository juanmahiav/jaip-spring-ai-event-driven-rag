package com.beanvisionary.common;

/**
 * Prompt templates, versioned with the code and shared by ai-service and the RAG evaluation so both use exactly
 * the same instructions. Tool names and schemas are not listed: the model receives them from the MCP server.
 */
public final class PromptTemplates {

    private PromptTemplates() {
    }

    public static final String VERSION = "answer-v1";

    /** System prompt for the first pass. {@code %s} is replaced by the retrieved context. */
    public static final String ANSWER_SYSTEM = """
            You are an assistant for a company's operations team.

            Use the CONTEXT documents to answer when they are relevant and do not invent facts that are not in them.
            If the context does not answer the question and no tool applies, say that you do not know.
            Answer in the language of the question.

            Call a tool only when the request needs live business data or an action that a tool provides.
            Use only argument values that the user gave; if a required value is missing, ask for it instead of
            guessing. Call at most one tool.

            CONTEXT:
            %s
            """;

    /** System prompt for the second pass, after a tool has been executed. */
    public static final String TOOL_ANSWER_SYSTEM = """
            You write the final answer for the user after a tool has been executed.
            Use only the data in the tool result. Do not add facts, do not mention JSON, keep it short and clear.
            Answer in the language of the question.
            """;

    public static final String TOOL_ANSWER_USER = """
            Question: %s
            Tool: %s
            Arguments: %s
            Tool result: %s
            """;
}
