/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import java.io.IOException;
import java.util.Map;
import com.ditrix.edt.mcp.server.protocol.JsonSchemaBuilder;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.utils.snapshot.ChangeArtifactWriter;
import com.ditrix.edt.mcp.server.utils.snapshot.ChangeArtifacts;
import com.ditrix.edt.mcp.server.utils.snapshot.ManualBuildEvidence;

public final class WriteChangeArtifactTool implements IMcpTool
{
    public static final String NAME = "write_change_artifact";
    @Override
    public String getName() { return NAME; }
    @Override
    public ResponseType getResponseType() { return ResponseType.JSON; }
    @Override
    public String getDescription()
    {
        return "Create a typed change document, update an exact revision or append an idempotent build event. "
            + "Full parameters and examples: call get_tool_guide('" + NAME + "').";
    }
    @Override
    public String getInputSchema()
    {
        return ReadChangeArtifactTool.scopeSchema().enumProperty("operation","Requested mutation.",true,"create","put","checkbox","append","appendMarkdown","storeManualEvidence")
            .stringProperty("kind","Registered document kind, including concept, architecture, datamodel, and exploreSummary.",true)
            .stringProperty("itemId","Capability path for a delta or evidence identifier.")
            .stringProperty("expectedRevision","Scoped revision or absent for initial creation.",true)
            .stringProperty("operationId","Canonical UUID for append or manual evidence retries.")
            .stringProperty("ownerKey","Owner key for a coordinated manual checkpoint.")
            .stringProperty("generation","Active change coordination generation for a manual checkpoint.")
            .stringProperty("coordinateRevision","Expected coordination revision for a manual checkpoint.")
            .stringProperty("base64","Exact payload bytes.",true).build();
    }
    @Override
    public String getOutputSchema()
    {
        return JsonSchemaBuilder.object().booleanProperty("success","Whether the operation succeeded.",true)
            .objectProperty("artifact","Resulting scoped revision and content hashes.")
            .objectProperty("material","Stored manual evidence coordinate, revision and digest.")
            .stringProperty("operationId","Append receipt key.").build();
    }
    @Override
    public String execute(Map<String,String> params)
    {
        String missing = JsonUtils.requireArguments(params,"repoId","projectName","branch","changeId","operation","kind","expectedRevision","base64");
        if (missing != null) { return missing; }
        try
        {
            String kind = JsonUtils.extractStringArgument(params, "kind");
            String item = JsonUtils.extractStringArgument(params, "itemId");
            var scope = ReadChangeArtifactTool.query(params);
            String operation = JsonUtils.extractStringArgument(params, "operation");
            String expected = JsonUtils.extractStringArgument(params, "expectedRevision");
            String id = JsonUtils.extractStringArgument(params, "operationId");
            String bytes = JsonUtils.extractStringArgument(params, "base64");
            String ownerKey = JsonUtils.extractStringArgument(params, "ownerKey");
            String generation = JsonUtils.extractStringArgument(params, "generation");
            String coordinateRevision = JsonUtils.extractStringArgument(params, "coordinateRevision");
            if ("storeManualEvidence".equals(operation))
            {
                var manual = new ManualBuildEvidence.Write(scope, new ManualBuildEvidence.Key(kind, item),
                    expected, id, bytes, ownerKey, generation, coordinateRevision);
                return ManualBuildEvidence.write(manual).toJson();
            }
            if (ownerKey != null || generation != null || coordinateRevision != null)
            {
                return ToolResult.error("Coordination parameters require a manual checkpoint.").toJson();
            }
            var request = new ChangeArtifactWriter.Request(scope, new ChangeArtifacts.Key(kind, item),
                operation, expected, id, bytes);
            return ChangeArtifactWriter.write(request).toJson();
        }
        catch (IOException e)
        {
            return com.ditrix.edt.mcp.server.utils.snapshot.ProjectSnapshotService.commitError(e).toJson();
        }
        catch (RuntimeException | LinkageError e) { return ToolResult.error("Invalid artifact input or unavailable transactional storage.").toJson(); }
    }
}
