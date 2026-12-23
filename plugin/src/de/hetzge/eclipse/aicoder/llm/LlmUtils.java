package de.hetzge.eclipse.aicoder.llm;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import org.apache.commons.lang3.StringUtils;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.Status;

import de.hetzge.eclipse.aicoder.AiCoderActivator;
import de.hetzge.eclipse.aicoder.next.NextEditRequest;
import de.hetzge.eclipse.aicoder.preferences.AiCoderPreferences;
import de.hetzge.eclipse.aicoder.util.JinjaUtils;
import de.hetzge.eclipse.aicoder.util.Utils;
import mjson.Json;

public final class LlmUtils {

	public static final List<String> OPENAI_REASONING_SUFFIXES = List.of(":minimal", ":low", ":medium", ":high", ":xhigh");

	public static final String OPENROUTER_BASE_URL = "https://openrouter.ai/api";
	public static final String MISTRAL_BASE_URL = "https://api.mistral.ai";
	private static final String CODESTRAL_BASE_URL = "https://codestral.mistral.ai";
	private static final String INCEPTIONLABS_BASE_URL = "https://api.inceptionlabs.ai";

	private static final HttpClient HTTP_CLIENT = HttpClient.newBuilder()
			.version(HttpClient.Version.HTTP_1_1) // force http 1.1, otherwise lm studio does not work (no response)
			.build();

	private LlmUtils() {
	}

	public static CompletableFuture<LlmResponse> executeGenerate(String systemPrompt, String prompt) {
		return execute(LlmOption.createGenerateModelOptionFromPreferences(), systemPrompt, prompt, null);
	}

	public static CompletableFuture<LlmResponse> executeEdit(String systemPrompt, String prompt) {
		return execute(LlmOption.createEditModelOptionFromPreferences(), systemPrompt, prompt, null);
	}

	public static CompletableFuture<LlmResponse> executeRerank(String systemPrompt, String prompt) {
		return execute(LlmOption.createRerankModelOptionFromPreferences(), systemPrompt, prompt, null); // TODO
	}

	public static CompletableFuture<LlmResponse> executeQuickFix(String systemPrompt, String prompt) {
		return execute(LlmOption.createQuickFixModelOptionFromPreferences(), systemPrompt, prompt, null);
	}

	public static CompletableFuture<LlmResponse> executeFillInTheMiddle(String prefix, String suffix) {
		return execute(LlmOption.createFillInMiddleModelOptionFromPreferences(), null, prefix, suffix);
	}

	public static CompletableFuture<LlmResponse> executeQuery(String systemPrompt, String prompt) {
		return execute(LlmOption.createQueryModelOptionFromPreferences(), systemPrompt, prompt, null);
	}

	public static CompletableFuture<LlmResponse> executeAgent(LlmOption llmModelOption, LlmRequest llmRequest) {
		return execute(llmModelOption, llmRequest);
	}

	private static CompletableFuture<LlmResponse> execute(LlmOption llmModelOption, String systemPrompt, String prompt, String suffix) {
		final List<LlmMessage> messages;
		if (suffix == null) {
			messages = List.of(
					new LlmMessage(LlmRole.SYSTEM, "", systemPrompt, List.of()),
					new LlmMessage(LlmRole.USER, "", prompt, List.of()));
		} else {
			messages = List.of();
		}
		final LlmRequest llmRequest = new LlmRequest(
				messages,
				List.of(),
				prompt,
				suffix);
		return execute(llmModelOption, llmRequest);
	}

	private static CompletableFuture<LlmResponse> execute(LlmOption llmModelOption, LlmRequest llmRequest) {
		AiCoderActivator.log().log(new Status(IStatus.INFO, AiCoderActivator.PLUGIN_ID, String.format("Executing LLM: %s", llmModelOption)));
		final LlmProvider provider = llmModelOption.provider();
		switch (provider) {
		case NONE:
			throw new IllegalStateException("No LLM provider selected.");
		case OLLAMA:
			return executeOllama(llmModelOption, llmRequest);
		case MISTRAL:
			return executeMistral(llmModelOption, llmRequest);
		case OPENAI:
			final String urlString = AiCoderPreferences.getOpenAiBaseUrl();
			final String openAiApiKey = AiCoderPreferences.getOpenAiApiKey();
			return executeOpenAi(urlString, openAiApiKey, llmModelOption, llmRequest);
		case OPENAI_2:
			final String openAi2UrlString = AiCoderPreferences.getOpenAi2BaseUrl();
			final String openAi2ApiKey = AiCoderPreferences.getOpenAi2ApiKey();
			return executeOpenAi(openAi2UrlString, openAi2ApiKey, llmModelOption, llmRequest);
		case OPENAI_3:
			final String openAi3UrlString = AiCoderPreferences.getOpenAi3BaseUrl();
			final String openAi3ApiKey = AiCoderPreferences.getOpenAi3ApiKey();
			return executeOpenAi(openAi3UrlString, openAi3ApiKey, llmModelOption, llmRequest);
		case OPENROUTER:
			final String openRouterUrlString = OPENROUTER_BASE_URL;
			final String openRouterApiKey = AiCoderPreferences.getOpenRouterApiKey();
			return executeOpenAi(openRouterUrlString, openRouterApiKey, llmModelOption, llmRequest);
		case INCEPTIONLABS:
			return executeInceptionLabs(llmModelOption, llmRequest);
		default:
			throw new IllegalStateException("Illegal provider: " + provider);
		}
	}

	private static CompletableFuture<LlmResponse> executeOllama(LlmOption llmModelOption, LlmRequest llmRequest) {
		final boolean isFillInTheMiddle = llmRequest.suffix() != null;
		final boolean isPseudoFim = isFillInTheMiddle && AiCoderPreferences.isEnablePseduoFim();
		final String urlString = AiCoderPreferences.getOllamaBaseUrl();
		final boolean multilineEnabled = AiCoderPreferences.isMultilineEnabled();
		final Json json = Json.object();
		json.set("model", llmModelOption.modelKey());
		json.set("stream", false);
		json.set("think", true);
		json.set("options", Json.object()
				.set("temperature", 0)
				.set("num_ctx", AiCoderPreferences.getOllamaNumCtx()));
		if (isFillInTheMiddle) {
			if (!isPseudoFim) {
				json.at("options").set("stop", createStop(multilineEnabled));
				final String fimTemplate = AiCoderPreferences.getFimTemplate();
				if (StringUtils.isNotBlank(fimTemplate)) {
					json.set("raw", true); // disable ollama's template engine
					json.set("prompt", JinjaUtils.applyTemplate(fimTemplate, Map.ofEntries(
							Map.entry("prefix", llmRequest.prefix()),
							Map.entry("suffix", llmRequest.suffix()))));
				} else {
					json.set("prompt", llmRequest.prefix());
					json.set("suffix", llmRequest.suffix());
				}
			} else {
				final String pseudoFimSystemPrompt = getPseduoFIMSystemPrompt();
				final String pseudoFimUserPrompt = JinjaUtils.applyTemplate(AiCoderPreferences.getFimTemplate(), Map.ofEntries(
						Map.entry("prefix", llmRequest.prefix()),
						Map.entry("suffix", llmRequest.suffix())));
				json.set("system", pseudoFimSystemPrompt);
				json.set("prompt", pseudoFimUserPrompt);
			}
			json.at("options").set("num_predict", AiCoderPreferences.getMaxTokens());
		} else {
			json.set("tools", createTools(llmRequest.toolDefinitions(), true));
			json.set("messages", llmRequest.messages().stream().map(message -> {
				final Json messageJson = Json.object()
						.set("role", message.role().name().toLowerCase())
						.set("content", message.content())
						.set("tool_name", message.toolCallId())
						.set("tool_calls", message.toolCallRequest().stream().map(toolCallRequest -> Json.object()
								.set("id", toolCallRequest.id())
								.set("type", toolCallRequest.type())
								.set("function", Json.object()
										.set("name", toolCallRequest.functionName())
										.set("arguments", toolCallRequest.arguments())))
								.toList());
				if (StringUtils.isNotBlank(message.reasoning())) {
					messageJson.set("thinking", message.reasoning());
				}
				return messageJson;
			}).toList());
		}
		final URI uri = URI.create(Utils.joinUriParts(List.of(urlString, isFillInTheMiddle ? "/api/generate" : "/api/chat")));
		final long beforeTimestamp = System.currentTimeMillis();
		final HttpRequest request = HttpRequest.newBuilder()
				.uri(uri)
				.header("Content-Type", "application/json")
				.header("Accept", "application/json")
				.timeout(AiCoderPreferences.getTimeout())
				.POST(HttpRequest.BodyPublishers.ofString(json.toString()))
				.build();
		return HTTP_CLIENT.sendAsync(request, HttpResponse.BodyHandlers.ofString())
				.thenApply(response -> handleLlmResponse(response, llmModelOption, beforeTimestamp));
	}

	private static CompletableFuture<LlmResponse> executeMistral(LlmOption llmModelOption, LlmRequest llmRequest) {
		final boolean isFillInTheMiddle = llmRequest.suffix() != null;
		final boolean isPseudoFim = isFillInTheMiddle && AiCoderPreferences.isEnablePseduoFim();
		final boolean useCodestralApi = isCodestralApiUsed(llmModelOption);
		final String urlString = useCodestralApi ? CODESTRAL_BASE_URL : MISTRAL_BASE_URL;
		final String apiKey = useCodestralApi ? AiCoderPreferences.getCodestralApiKey() : AiCoderPreferences.getMistralApiKey();
		final boolean multilineEnabled = AiCoderPreferences.isMultilineEnabled();
		final Json json = Json.object();
		json.set("model", llmModelOption.modelKey());
		// NOTE: mistral models that are controlled by 'reasoning_effort' do not allow to set the
		// temperature (error code 3051), therefore no temperature is sent at all
		if (isFillInTheMiddle) {
			if (!isPseudoFim) {
				json.set("prompt", llmRequest.prefix());
				json.set("suffix", llmRequest.suffix());
				json.set("max_tokens", AiCoderPreferences.getMaxTokens());
				json.set("stop", createStop(multilineEnabled));
			} else {
				final String pseudoFimSystemPrompt = getPseduoFIMSystemPrompt();
				final String pseudoFimUserPrompt = JinjaUtils.applyTemplate(AiCoderPreferences.getFimTemplate(), Map.ofEntries(
						Map.entry("prefix", llmRequest.prefix()),
						Map.entry("suffix", llmRequest.suffix())));
				json.set("max_tokens", AiCoderPreferences.getMaxTokens());
				json.set("messages", createMessages(pseudoFimSystemPrompt, pseudoFimUserPrompt));
			}
		} else {
			json.set("tools", createTools(llmRequest.toolDefinitions(), false));
			// NOTE: mistral does not support the openai 'reasoning_content' field, reasoning blocks can only be
			// replayed with their signature (see ThinkChunk), therefore no reasoning is sent back
			json.set("messages", createMessages(llmRequest.messages(), false));
		}
		final String path = isFillInTheMiddle && !isPseudoFim ? "/v1/fim/completions" : "/v1/chat/completions";
		final URI uri = URI.create(Utils.joinUriParts(List.of(urlString, path)));
		final long beforeTimestamp = System.currentTimeMillis();
		final HttpRequest request = HttpRequest.newBuilder()
				.uri(uri)
				.header("Content-Type", "application/json")
				.header("Accept", "application/json")
				.header("Authorization", "Bearer " + apiKey)
				.timeout(AiCoderPreferences.getTimeout())
				.POST(HttpRequest.BodyPublishers.ofString(json.toString()))
				.build();
		return HTTP_CLIENT.sendAsync(request, HttpResponse.BodyHandlers.ofString())
				.thenApply(response -> handleLlmResponse(response, llmModelOption, beforeTimestamp));
	}

	/**
	 * Codestral models can be used with the dedicated (free) codestral api key. All other models require the
	 * regular mistral api key. If no codestral api key is configured the codestral models are requested with
	 * the regular mistral api key.
	 */
	private static boolean isCodestralApiUsed(LlmOption llmModelOption) {
		return isCodestralModel(llmModelOption.modelKey()) && StringUtils.isNotBlank(AiCoderPreferences.getCodestralApiKey());
	}

	private static boolean isCodestralModel(String modelKey) {
		return StringUtils.containsIgnoreCase(modelKey, "codestral");
	}

	private static CompletableFuture<LlmResponse> executeOpenAi(String urlString, String openAiApiKey, LlmOption llmModelOption, LlmRequest llmRequest) {
		final String modelKeyLower = llmModelOption.modelKey().toLowerCase();
		if (urlString.startsWith("https://api.openai.com") && (modelKeyLower.contains("-codex") || modelKeyLower.startsWith("gpt-"))) {
			return executeOpenAiResponseApi(urlString, openAiApiKey, llmModelOption, llmRequest);
		}

		final boolean isFillInTheMiddle = llmRequest.suffix() != null;
		final boolean isPseudoFim = isFillInTheMiddle && AiCoderPreferences.isEnablePseduoFim();
		final String reasoningSuffix = OPENAI_REASONING_SUFFIXES.stream()
				.filter(it -> llmModelOption.modelKey().endsWith(it))
				.findFirst()
				.orElse(null);
		final String model = reasoningSuffix != null
				? llmModelOption.modelKey().substring(0, llmModelOption.modelKey().length() - reasoningSuffix.length())
				: llmModelOption.modelKey();
		final Json json = Json.object();
		json.set("model", model);
		if (reasoningSuffix != null) {
			json.set("reasoning_effort", reasoningSuffix.substring(1));
		}
		if (isFillInTheMiddle) {
			final String fimTemplatePrompt = JinjaUtils.applyTemplate(AiCoderPreferences.getFimTemplate(), Map.ofEntries(
					Map.entry("prefix", llmRequest.prefix()),
					Map.entry("suffix", llmRequest.suffix())));
			if (!isPseudoFim) {
				json.set("prompt", fimTemplatePrompt);
				json.set("max_tokens", AiCoderPreferences.getMaxTokens());
				json.set("stop", createStop(AiCoderPreferences.isMultilineEnabled()));
			} else {
				final String pseudoFimSystemPrompt = getPseduoFIMSystemPrompt();
				json.set("messages", createMessages(pseudoFimSystemPrompt, fimTemplatePrompt));
			}
		} else {
			json.set("tools", createTools(llmRequest.toolDefinitions(), true));
			json.set("messages", createMessages(llmRequest.messages()));
		}
		final String path = isFillInTheMiddle && !isPseudoFim ? "/v1/completions" : "/v1/chat/completions";
		final URI uri = URI.create(Utils.joinUriParts(List.of(urlString, path)));
		final long beforeTimestamp = System.currentTimeMillis();
		final HttpRequest request = HttpRequest.newBuilder()
				.uri(uri)
				.header("Content-Type", "application/json")
				.header("Accept", "application/json")
				.header("Authorization", "Bearer " + openAiApiKey)
				.timeout(AiCoderPreferences.getTimeout())
				.POST(HttpRequest.BodyPublishers.ofString(json.toString()))
				.build();
		return HTTP_CLIENT.sendAsync(request, HttpResponse.BodyHandlers.ofString())
				.thenApply(response -> handleLlmResponse(response, llmModelOption, beforeTimestamp));
	}

	private static CompletableFuture<LlmResponse> executeOpenAiResponseApi(String urlString, String openAiApiKey, LlmOption llmModelOption, LlmRequest llmRequest) {
		final String reasoningSuffix = OPENAI_REASONING_SUFFIXES.stream()
				.filter(it -> llmModelOption.modelKey().endsWith(it))
				.findFirst()
				.orElse(null);
		final String model = reasoningSuffix != null
				? llmModelOption.modelKey().substring(0, llmModelOption.modelKey().length() - reasoningSuffix.length())
				: llmModelOption.modelKey();
		final Json body = Json.object()
				.set("model", model);
		if (reasoningSuffix != null) {
			body.set("reasoning", Json.object().set("effort", reasoningSuffix.substring(1)));
		}
		body.set("input", llmRequest.messages().stream().flatMap(message -> {
			if (message.toolCallId() != null) {
				return List.of(Json.object()
						.set("type", "function_call_output")
						.set("call_id", message.toolCallId())
						.set("output", message.content())).stream();
			} else if (message.toolCallRequest() != null && !message.toolCallRequest().isEmpty()) {
				return message.toolCallRequest().stream().map(toolCallRequest -> Json.object()
						.set("type", "function_call")
						.set("call_id", toolCallRequest.id())
						.set("name", toolCallRequest.functionName())
						.set("arguments", toolCallRequest.arguments().toString()));
			} else {
				final Json messageJson = Json.object()
						.set("type", "message")
						.set("role", message.role().name().toLowerCase())
						.set("content", Json.array(Json.object()
								.set("type", message.role() == LlmRole.ASSISTANT ? "output_text" : "input_text")
								.set("text", message.content())));
				if (StringUtils.isNotBlank(message.reasoning())) {
					messageJson.set("reasoning_content", message.reasoning());
				}
				return List.of(messageJson).stream();
			}
		}).toList());
		if (!llmRequest.toolDefinitions().isEmpty()) {
			body.set("tools", llmRequest.toolDefinitions().stream()
					.map(toolDefinition -> Json.object()
							.set("type", "function")
							.set("name", toolDefinition.json().at("name").asString())
							.set("description", toolDefinition.json().at("description"))
							.set("parameters", toolDefinition.json().at("parameters")))
					.toList());
		}
		final URI uri = URI.create(Utils.joinUriParts(List.of(urlString, "/v1/responses")));
		final long beforeTimestamp = System.currentTimeMillis();
		final HttpRequest request = HttpRequest.newBuilder()
				.uri(uri)
				.header("Content-Type", "application/json")
				.header("Accept", "application/json")
				.header("Authorization", "Bearer " + openAiApiKey)
				.timeout(AiCoderPreferences.getTimeout())
				.POST(HttpRequest.BodyPublishers.ofString(body.toString()))
				.build();
		return HTTP_CLIENT.sendAsync(request, HttpResponse.BodyHandlers.ofString())
				.thenApply(response -> handleLlmResponse(response, llmModelOption, beforeTimestamp));
	}

	private static CompletableFuture<LlmResponse> executeInceptionLabs(LlmOption llmModelOption, LlmRequest llmRequest) {
		final boolean isFillInTheMiddle = llmRequest.suffix() != null;
		final boolean isPseudoFim = isFillInTheMiddle && AiCoderPreferences.isEnablePseduoFim();
		final String urlString = INCEPTIONLABS_BASE_URL;
		final String inceptionApiKey = AiCoderPreferences.getInceptionLabsApiKey();
		final boolean multilineEnabled = AiCoderPreferences.isMultilineEnabled();
		final Json json = Json.object();
		json.set("model", llmModelOption.modelKey());
		json.set("temperature", 0);
		if (isFillInTheMiddle) {
			if (!isPseudoFim) {
				json.set("prompt", llmRequest.prefix());
				json.set("suffix", llmRequest.suffix());
				json.set("max_tokens", AiCoderPreferences.getMaxTokens());
				json.set("stop", createStop(multilineEnabled));
			} else {
				final String pseudoFimSystemPrompt = getPseduoFIMSystemPrompt();
				final String pseudoFimUserPrompt = JinjaUtils.applyTemplate(AiCoderPreferences.getFimTemplate(), Map.ofEntries(
						Map.entry("prefix", llmRequest.prefix()),
						Map.entry("suffix", llmRequest.suffix())));
				json.set("messages", createMessages(pseudoFimSystemPrompt, pseudoFimUserPrompt));
			}
		} else {
			json.set("messages", createMessages(llmRequest.messages()));
		}
		final String path = isFillInTheMiddle && !isPseudoFim ? "/v1/fim/completions" : "/v1/chat/completions";
		final URI uri = URI.create(Utils.joinUriParts(List.of(urlString, path)));
		final long beforeTimestamp = System.currentTimeMillis();
		final HttpRequest request = HttpRequest.newBuilder()
				.uri(uri)
				.header("Content-Type", "application/json")
				.header("Accept", "application/json")
				.header("Authorization", "Bearer " + inceptionApiKey)
				.timeout(AiCoderPreferences.getTimeout())
				.POST(HttpRequest.BodyPublishers.ofString(json.toString()))
				.build();
		return HTTP_CLIENT.sendAsync(request, HttpResponse.BodyHandlers.ofString())
				.thenApply(response -> handleLlmResponse(response, llmModelOption, beforeTimestamp));
	}

	public static CompletableFuture<LlmResponse> executeNextEdit(NextEditRequest request) {
		final LlmOption llmModelOption = LlmOption.createNextEditModelOptionFromPreferences();
		if (llmModelOption.provider() != LlmProvider.INCEPTIONLABS) {
			throw new IllegalArgumentException("Only InceptionLabs is currently supported for next edit.");
		}
		final String urlString = INCEPTIONLABS_BASE_URL;
		final String inceptionApiKey = AiCoderPreferences.getInceptionLabsApiKey();
		final Json json = Json.object();
		json.set("model", llmModelOption.modelKey());
		json.set("messages", Json.array()
				.add(Json.object()
						.set("role", "user")
						.set("content", request.toInceptionLabsNextEditPrompt())));

		final URI uri = URI.create(Utils.joinUriParts(List.of(urlString, "/v1/edit/completions")));
		final long beforeTimestamp = System.currentTimeMillis();
		final HttpRequest httpRequest = HttpRequest.newBuilder()
				.uri(uri)
				.header("Content-Type", "application/json")
				.header("Accept", "application/json")
				.header("Authorization", "Bearer " + inceptionApiKey)
				.timeout(AiCoderPreferences.getTimeout())
				.POST(HttpRequest.BodyPublishers.ofString(json.toString()))
				.build();
		return HTTP_CLIENT.sendAsync(httpRequest, HttpResponse.BodyHandlers.ofString())
				.thenApply(response -> handleLlmResponse(response, llmModelOption, beforeTimestamp));
	}

	private static String getPseduoFIMSystemPrompt() {
		final String systemPrompt = AiCoderPreferences.getPseudoFimSystemPrompt();
		final boolean isMultilineEnabled = AiCoderPreferences.isMultilineEnabled();
		return systemPrompt + (isMultilineEnabled ? "" : "\n- Only generate a single line of code. The user expects only the completion of the current line.");
	}

	/**
	 * Builds the tools array for the openai compatible chat completions request format. The tool definitions
	 * contain an additional 'type' field (used by the openai responses api) which is not allowed inside the
	 * function object by all providers (e.g. the mistral api rejects it), therefore it can be omitted.
	 */
	private static List<Json> createTools(List<LlmToolDefinition> toolDefinitions, boolean includeFunctionType) {
		return toolDefinitions.stream().map(toolDefinition -> {
			final Json definition = toolDefinition.json();
			final Json function = includeFunctionType
					? definition
					: Json.object()
							.set("name", definition.at("name"))
							.set("description", definition.at("description"))
							.set("parameters", definition.at("parameters"));
			return Json.object()
					.set("type", "function")
					.set("function", function);
		}).toList();
	}

	private static Json createStop(final boolean multilineEnabled) {
		return Json.array()
				.add(multilineEnabled ? "\n\n" : "\n")
				.add(multilineEnabled ? "\r\n\r\n" : "\r\n");
	}

	private static Json createMessages(String systemPrompt, String prompt) {
		return Json.array()
				.add(Json.object()
						.set("role", "system")
						.set("content", systemPrompt))
				.add(Json.object()
						.set("role", "user")
						.set("content", prompt));
	}

	private static Json createMessages(List<LlmMessage> messages) {
		return createMessages(messages, true);
	}

	private static Json createMessages(List<LlmMessage> messages, boolean includeReasoning) {
		final Json array = Json.array();
		for (final LlmMessage message : messages) {
			final Json messageJson = Json.object()
					.set("role", message.role().name().toLowerCase())
					.set("content", message.content());
			if (message.toolCallId() != null) {
				messageJson.set("tool_call_id", message.toolCallId());
			}
			if (message.toolCallRequest() != null && !message.toolCallRequest().isEmpty()) {
				messageJson.set("tool_calls", Json.array(message.toolCallRequest().stream()
						.map(toolCallRequest -> Json.object()
								.set("id", toolCallRequest.id())
								.set("type", toolCallRequest.type())
								.set("function", Json.object()
										.set("name", toolCallRequest.functionName())
										.set("arguments", toolCallRequest.arguments().toString())))
						.toArray()));
			}
			if (includeReasoning && StringUtils.isNotBlank(message.reasoning())) {
				messageJson.set("reasoning_content", message.reasoning());
			}
			array.add(messageJson);
		}
		return array;
	}

	private static LlmResponse handleLlmResponse(HttpResponse<String> response, LlmOption llmModelOption, long beforeTimestamp) {
		final Duration duration = Duration.ofMillis(System.currentTimeMillis() - beforeTimestamp);
		final Json responseJson = safeReadJson(response.body());
		return new LlmResponse(response.statusCode(), llmModelOption, responseJson, duration);
	}

	private static Json safeReadJson(String value) {
		try {
			return Json.read(value);
		} catch (final Exception exception) {
			AiCoderActivator.log().warn("Failed to parse JSON ... fallback");
			return Json.object().set("content", value);
		}
	}

}