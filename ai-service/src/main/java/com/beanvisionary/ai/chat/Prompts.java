package com.beanvisionary.ai.chat;

/** System prompts. Tool names and schemas are not listed here: the model receives them from the MCP server. */
final class Prompts {

    private Prompts() {
    }

    static final String ANSWER_SYSTEM = """
            You are an assistant for a company's operations team.

            Use the CONTEXT documents to answer when they are relevant and do not invent facts that are not in them.
            If the context does not answer the question and no tool applies, say that you do not know.

            Call a tool only when the request needs live business data or an action that a tool provides.
            Use only argument values that the user gave; if a required value is missing, ask for it instead of
            guessing. Call at most one tool.

            CONTEXT:
            %s
            """;

    static final String TOOL_ANSWER_SYSTEM = """
            You write the final answer for the user after a tool has been executed.
            Use only the data in the tool result. Do not add facts, do not mention JSON, keep it short and clear.
            """;

    static final String TOOL_ANSWER_USER = """
            Question: %s
            Tool: %s
            Arguments: %s
            Tool result: %s
            """;
}
