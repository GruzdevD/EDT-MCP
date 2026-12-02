/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import java.io.IOException;
import java.util.Map;
import java.util.UUID;
import com.ditrix.edt.mcp.server.protocol.JsonSchemaBuilder;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.utils.snapshot.ReviewEvidence;
import com.ditrix.edt.mcp.server.utils.snapshot.ManualBuildEvidence;

public final class InspectChangeEvidenceTool implements IMcpTool
{
    public static final String NAME = "inspect_change_evidence";
    @Override public String getName() { return NAME; }
    @Override public ResponseType getResponseType() { return ResponseType.JSON; }
    @Override public String getDescription()
    {
        return "Recover retained build results, commit receipts and baseline comparisons. Full parameters and examples: call get_tool_guide('" + NAME + "').";
    }
    @Override public String getInputSchema()
    {
        return ReadChangeArtifactTool.scopeSchema().stringProperty("cycle","Review cycle identifier.")
            .enumProperty("view","Evidence operation.",true,"list","job","files","content","compare","receipts","manualList","manualRead")
            .stringProperty("kind","Manual evidence kind for manualRead.")
            .stringProperty("itemId","Manual evidence item identifier for manualRead.")
            .stringProperty("jobId","Retained job UUID.").stringProperty("group","production, tests or documents.")
            .stringProperty("digest","Listed content or report SHA-256.").stringProperty("targetSha","Reachable full target SHA.")
            .objectProperty("documentRevisions","Exact normative revision map for document comparison.")
            .objectProperty("historyCursors","Reachability continuations by unresolved EDT project name.")
            .stringProperty("cursor","Continuation returned for this request.").build();
    }
    @Override public String getOutputSchema()
    {
        return JsonSchemaBuilder.object().booleanProperty("success","Whether the operation succeeded.",true)
            .objectArrayProperty("entries","Page of scoped evidence.").stringProperty("base64","Exact content bytes.")
            .stringProperty("historyCursor","Continue proving the unresolved project's historical revision.")
            .stringProperty("reason","Incomplete historical verification reason.")
            .objectProperty("material","Manual evidence coordinate, revision and digest.")
            .booleanProperty("complete","Whether the page is final.").stringProperty("nextCursor","Continuation.").build();
    }
    @Override public String execute(Map<String,String> params)
    {
        String missing = JsonUtils.requireArguments(params,"repoId","projectName","branch","changeId","view");
        if (missing != null) { return missing; }
        try
        {
            var scope = ReadChangeArtifactTool.query(params);
            String view = JsonUtils.extractStringArgument(params, "view");
            String kind = JsonUtils.extractStringArgument(params, "kind");
            String item = JsonUtils.extractStringArgument(params, "itemId");
            if ("manualList".equals(view) || "manualRead".equals(view))
            {
                if ("manualRead".equals(view) != (kind != null && item != null)
                    || "manualList".equals(view) && (kind != null || item != null))
                {
                    return ToolResult.error("Manual read requires kind and itemId; manual list requires the change route.").toJson();
                }
                return ManualBuildEvidence.read(scope, kind == null ? null : new ManualBuildEvidence.Key(kind, item))
                    .toJson();
            }
            if (kind != null || item != null)
            {
                return ToolResult.error("kind and itemId require manualRead.").toJson();
            }
            String id = JsonUtils.extractStringArgument(params,"jobId");
            String revisions = JsonUtils.extractStringArgument(params,"documentRevisions");
            String history = JsonUtils.extractStringArgument(params, "historyCursors");
            Map<String,String> selected = revisions == null ? null : stringMap(revisions);
            return ReviewEvidence.inspect(new ReviewEvidence.Request(scope.repoId(),scope.projectName(),scope.branch(),scope.changeId(),
                JsonUtils.extractStringArgument(params,"cycle"),view,id == null ? null : UUID.fromString(id),
                JsonUtils.extractStringArgument(params,"group"),JsonUtils.extractStringArgument(params,"digest"),JsonUtils.extractStringArgument(params,"targetSha"),
                selected, JsonUtils.extractStringArgument(params,"cursor"), history == null ? Map.of() : stringMap(history))).toJson();
        }
        catch (com.ditrix.edt.mcp.server.utils.snapshot.CommitReachability.Pending pending) { return pending.result().toJson(); }
        catch (IOException e) { return ToolResult.error(e.getMessage()).toJson(); }
        catch (RuntimeException | LinkageError e) { return ToolResult.error("Evidence unavailable.").toJson(); }
    }

    private static Map<String, String> stringMap(String input) throws IOException
    {
        Map<String, String> result = new java.util.TreeMap<>();
        for (var entry : com.google.gson.JsonParser.parseString(input).getAsJsonObject().entrySet())
        {
            if (!entry.getValue().isJsonPrimitive() || !entry.getValue().getAsJsonPrimitive().isString())
            {
                throw new IOException("Expected a map of string coordinates.");
            }
            result.put(entry.getKey(), entry.getValue().getAsString());
        }
        return result;
    }
}
