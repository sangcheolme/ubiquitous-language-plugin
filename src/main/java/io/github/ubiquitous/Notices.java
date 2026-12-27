package io.github.ubiquitous;

import com.intellij.notification.Notification;
import com.intellij.notification.NotificationGroupManager;
import com.intellij.notification.NotificationType;
import com.intellij.openapi.util.text.StringUtil;

/** 알림. IDE는 알림의 글을 HTML로 읽으므로, 용어나 AI의 답에 든 List<String> 같은 글자가 사라지지 않게 바꿔 넣는다. */
public final class Notices {

    private Notices() {
    }

    public static Notification create(String message, NotificationType type) {
        return NotificationGroupManager.getInstance().getNotificationGroup("Ubiquitous Language").createNotification(html(message), type);
    }

    static String html(String message) {
        return StringUtil.escapeXmlEntities(message).replace("\n", "<br>");
    }
}
