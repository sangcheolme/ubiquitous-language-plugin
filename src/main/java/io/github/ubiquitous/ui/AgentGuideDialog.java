package io.github.ubiquitous.ui;

import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.DialogWrapper;
import com.intellij.ui.components.JBCheckBox;
import com.intellij.ui.components.JBScrollPane;
import com.intellij.ui.components.JBTextArea;
import com.intellij.util.ui.FormBuilder;
import com.intellij.util.ui.JBUI;
import io.github.ubiquitous.glossary.AgentGuide;

import javax.swing.JComponent;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 지침 파일에 넣을 문장을 먼저 보여 주고, 넣을 파일을 고르게 한다. */
public final class AgentGuideDialog extends DialogWrapper {

    private final Map<String, JBCheckBox> files = new LinkedHashMap<>();

    public AgentGuideDialog(Project project) {
        super(project);
        for (AgentGuide.Target target : AgentGuide.targets(project)) {
            String state = target.added() ? "이미 추가됨" : target.exists() ? "파일 끝에 추가" : "새로 만듦";
            JBCheckBox box = new JBCheckBox(target.file() + " (" + target.agents() + ") - " + state, target.recommended());
            box.setEnabled(!target.added());
            box.addActionListener(event -> update());
            files.put(target.file(), box);
        }
        setTitle("에이전트 지침 추가");
        setOKButtonText("추가");
        init();
        update();
    }

    private void update() {
        setOKActionEnabled(!selectedFiles().isEmpty());
    }

    public List<String> selectedFiles() {
        return files.entrySet().stream().filter(entry -> entry.getValue().isEnabled() && entry.getValue().isSelected())
                .map(Map.Entry::getKey).toList();
    }

    @Override
    protected JComponent createCenterPanel() {
        JBTextArea text = new JBTextArea(AgentGuide.TEXT.strip(), 5, 60);
        text.setEditable(false);
        text.setLineWrap(true);
        text.setBorder(JBUI.Borders.empty(6));
        FormBuilder form = FormBuilder.createFormBuilder()
                .addLabeledComponent("아래 문장을 프로젝트의 지침 파일에 넣습니다.", new JBScrollPane(text), true);
        files.values().forEach(form::addComponent);
        return form.addTooltip("IDE 밖에서 실행한 에이전트는 Settings > Tools > MCP Server를 켜고 연결해야 도구를 쓸 수 있습니다.")
                .getPanel();
    }
}
