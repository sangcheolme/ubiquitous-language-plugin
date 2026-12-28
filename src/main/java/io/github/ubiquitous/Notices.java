package io.github.ubiquitous;

import com.intellij.notification.Notification;
import com.intellij.notification.NotificationGroupManager;
import com.intellij.notification.NotificationType;
import com.intellij.openapi.util.text.StringUtil;

/**
 * Notifications. The IDE reads their text as HTML, so characters such as {@code List<String>} in a term or an AI answer
 * are escaped to keep them visible.
 */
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
