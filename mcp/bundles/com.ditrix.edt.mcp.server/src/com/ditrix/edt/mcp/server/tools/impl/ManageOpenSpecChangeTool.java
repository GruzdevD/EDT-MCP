package com.ditrix.edt.mcp.server.tools.impl;

import java.io.IOException;
import java.util.Map;
import com.ditrix.edt.mcp.server.protocol.JsonSchemaBuilder;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.utils.snapshot.OpenSpecLifecycle;

public final class ManageOpenSpecChangeTool implements IMcpTool
{
    public static final String NAME = "manage_openspec_change";
    @Override public String getName() { return NAME; }
    @Override public ResponseType getResponseType() { return ResponseType.JSON; }
    @Override public String getDescription() { return "Create an OpenSpec change, prepare or confirm its design/archive commit, or recover an archive receipt."; }
    @Override public String getInputSchema()
    {
        return ReadChangeArtifactTool.scopeSchema().enumProperty("operation","Lifecycle operation.",true,"create","preview","read","confirm","replan","relocateEvidence","receipt")
            .enumProperty("phase","Phase for preview, read, confirm or archive receipt lookup.","design","archive")
            .enumProperty("designReason","Optional approved design commit message suffix.",
                "committee not-required","confluence page + committee required","committee approved")
            .stringProperty("path","OpenSpec path in a preview, or change-relative temporary evidence path.").integerProperty("offset","Byte offset for read.")
            .stringProperty("digest","Expected SHA-256 for evidence relocation.")
            .stringProperty("validationReceiptId","Successful strict validation receipt ID for archive confirm.")
            .stringProperty("commitSha","Optional full commit SHA for archive receipt lookup.")
            .stringProperty("operationId","Stable UUID for create, the returned plan UUID for read/confirm, or an exact archive receipt selector.").build();
    }
    @Override public String getOutputSchema()
    {
        return JsonSchemaBuilder.object().booleanProperty("success","Request processed.",true).stringProperty("status","Lifecycle result.")
            .stringProperty("path","OpenSpec path in a preview, or change-relative temporary evidence path.").integerProperty("offset","Byte offset for read.")
            .stringProperty("digest","Expected SHA-256 for evidence relocation.").stringProperty("operationId","Create receipt.").stringProperty("planId","Phase plan UUID.")
            .stringProperty("commitSha","Resulting commit.").stringProperty("parentSha","Parent.").stringProperty("treeId","Reviewed tree.")
            .stringProperty("message","Commit message.").stringArrayProperty("paths","Scope of phase plan.").stringProperty("base64","Candidate bytes.")
            .stringProperty("blobId","Git blob ID.").integerProperty("nextOffset","Next byte offset.").booleanProperty("complete","Final page.")
            .objectProperty("validationReceipt","Strict checks bound to the archive plan and journal revision.")
            .objectProperty("changeValidation","Source validation diagnostic if no candidate tree could be prepared.")
            .stringProperty("validationReceiptId","Receipt required for repeating archive confirmation.")
            .stringProperty("retainUntil","UTC archive receipt expiry.").objectArrayProperty("matches","Selectors for ambiguous archive lookup.").build();
    }
    @Override public String execute(Map<String,String> params)
    {
        String missing = JsonUtils.requireArguments(params,"repoId","projectName","branch","changeId","operation");
        if (missing != null) { return missing; }
        try
        {
            var query = ReadChangeArtifactTool.query(params);
            String operation = JsonUtils.extractStringArgument(params, "operation");
            String path = JsonUtils.extractStringArgument(params, "path");
            if ("relocateEvidence".equals(operation))
            {
                return com.ditrix.edt.mcp.server.utils.snapshot.OpenSpecEvidence.relocate(query, path,
                    JsonUtils.extractStringArgument(params, "digest")).toJson();
            }
            return OpenSpecLifecycle.execute(query, operation, JsonUtils.extractStringArgument(params, "phase"),
                JsonUtils.extractStringArgument(params, "operationId"), path,
                params.containsKey("offset") ? JsonUtils.extractIntArgument(params, "offset", -1) : 0,
                JsonUtils.extractStringArgument(params,"validationReceiptId"),JsonUtils.extractStringArgument(params,"commitSha"),
                JsonUtils.extractStringArgument(params,"designReason")).toJson();
        }
        catch (IOException e) { return ToolResult.error(e.getMessage()).toJson(); }
        catch (RuntimeException | LinkageError e) { return ToolResult.error("Invalid or unavailable change lifecycle operation.").toJson(); }
    }
}
