package com.gode.domain.agent.service.runtime.plugin.builtin;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gode.domain.agent.service.runtime.editor.EditorTool;
import com.gode.domain.agent.service.runtime.plugin.*;
import com.gode.domain.workbench.editor.adapter.port.IEditorPort;

public record EditorToolsPlugin(IEditorPort editor, ObjectMapper json) implements HarnessPlugin {
    public String id() { return "editor-tools"; }
    public void apply(PluginContext context) {
        context.register(new EditorTool(editor, json, true));
        context.register(new EditorTool(editor, json, false));
    }
}
