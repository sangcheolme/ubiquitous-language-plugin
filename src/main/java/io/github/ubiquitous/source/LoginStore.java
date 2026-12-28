package io.github.ubiquitous.source;

import com.google.gson.Gson;
import com.google.gson.JsonParseException;
import com.intellij.credentialStore.CredentialAttributes;
import com.intellij.credentialStore.CredentialAttributesKt;
import com.intellij.credentialStore.Credentials;
import com.intellij.ide.passwordSafe.PasswordSafe;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/**
 * Keeps logins of external services in the IDE's password store. A locked store blocks, so call this in the background.
 */
public final class LoginStore {

    private static final String ALL = "logins";

    private final String service;

    /** {@code service} is the name shown in the password store. Changing it loses the stored logins. */
    public LoginStore(String service) {
        this.service = "Ubiquitous Language " + service;
    }

    private CredentialAttributes key(String name) {
        return new CredentialAttributes(CredentialAttributesKt.generateServiceName(service, name));
    }

    /**
     * {@code owner} is the app or account that received the value. A value stored for another owner is useless, so the
     * result is null.
     */
    public @Nullable String get(String name, String owner) {
        Credentials saved = PasswordSafe.getInstance().get(key(name));
        // Up to 0.17 the owner was not stored
        return saved == null || saved.getUserName() != null && !saved.getUserName().equals(owner) ? null : saved.getPasswordAsString();
    }

    /** The logins of several accounts. {@code type} is an array type. Empty when they cannot be read. */
    public <T> List<T> all(Class<T[]> type) {
        String saved = get(ALL, "");
        try {
            return saved == null ? List.of() : List.of(new Gson().fromJson(saved, type));
        } catch (JsonParseException e) {
            return List.of();
        }
    }

    /** The password store cannot list names, so all logins go into one entry. */
    public void setAll(List<?> logins) {
        set(ALL, "", logins.isEmpty() ? null : new Gson().toJson(logins));
    }

    /** A null {@code value} removes the entry. */
    public void set(String name, String owner, @Nullable String value) {
        PasswordSafe.getInstance().set(key(name), value == null ? null : new Credentials(owner, value));
    }
}
