package io.github.ubiquitous.source;

import com.intellij.credentialStore.CredentialAttributes;
import com.intellij.credentialStore.CredentialAttributesKt;
import com.intellij.credentialStore.Credentials;
import com.intellij.ide.passwordSafe.PasswordSafe;
import org.jetbrains.annotations.Nullable;

/** 외부 서비스의 로그인 정보를 IDE의 암호 저장소에 둔다. 저장소가 잠겨 있으면 기다리므로 백그라운드에서 부른다. */
public final class LoginStore {

    private final String service;

    /** service는 암호 저장소에 보이는 이름이다. 바꾸면 저장해 둔 로그인을 찾지 못한다. */
    public LoginStore(String service) {
        this.service = "Ubiquitous Language " + service;
    }

    private CredentialAttributes key(String name) {
        return new CredentialAttributes(CredentialAttributesKt.generateServiceName(service, name));
    }

    /** owner는 이 값을 받은 앱이나 계정이다. 다른 owner로 저장한 값이면 쓸 수 없으므로 null이다. */
    public @Nullable String get(String name, String owner) {
        Credentials saved = PasswordSafe.getInstance().get(key(name));
        // 0.17까지는 owner를 적지 않았다
        return saved == null || saved.getUserName() != null && !saved.getUserName().equals(owner) ? null : saved.getPasswordAsString();
    }

    /** value가 null이면 지운다. */
    public void set(String name, String owner, @Nullable String value) {
        PasswordSafe.getInstance().set(key(name), value == null ? null : new Credentials(owner, value));
    }
}
