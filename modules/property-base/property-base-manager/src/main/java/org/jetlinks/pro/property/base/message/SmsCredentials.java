package org.jetlinks.pro.property.base.message;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.jetlinks.pro.property.base.message.MessageModels.*;

import org.hswebframework.web.exception.BusinessException;
import org.jetlinks.pro.property.base.message.MessageAccess.Actor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;

/** 同一账号批量绑定时，各项目独立加密。密文绑定租户、应用、空间根节点和 AccessKey ID。 */
@Component
final class SmsCredentials {
    private static final int IV_BYTES = 12;
    private final SecureRandom random = new SecureRandom();
    private final String key;

    SmsCredentials(@Value("${property.sms.encryption-key:}") String key) {
        this.key = key;
    }

    String encrypt(Actor actor, String id, String secret) {
        byte[] iv = new byte[IV_BYTES];
        random.nextBytes(iv);
        try {
            byte[] encrypted = cipher(Cipher.ENCRYPT_MODE, actor, id, iv).doFinal(secret.getBytes(UTF_8));
            return Base64.getEncoder().encodeToString(
                    ByteBuffer.allocate(iv.length + encrypted.length).put(iv).put(encrypted).array());
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            throw keyError();
        }
    }

    String decrypt(Actor actor, String id, String encrypted) {
        check(text(encrypted), "sms_secret");
        try {
            byte[] data = Base64.getDecoder().decode(encrypted);
            if (data.length <= IV_BYTES + 16) throw keyError();
            byte[] iv = new byte[IV_BYTES];
            ByteBuffer.wrap(data).get(iv);
            return new String(cipher(Cipher.DECRYPT_MODE, actor, id, iv)
                    .doFinal(data, IV_BYTES, data.length - IV_BYTES), UTF_8);
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            throw keyError();
        }
    }

    private Cipher cipher(int mode, Actor actor, String id, byte[] iv) throws GeneralSecurityException {
        byte[] bytes = Base64.getDecoder().decode(key);
        if (bytes.length != 32) throw keyError();
        var cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(mode, new SecretKeySpec(bytes, "AES"), new GCMParameterSpec(128, iv));
        cipher.updateAAD(MessageStore.key(actor, "sms", id).getBytes(UTF_8));
        return cipher;
    }

    private static BusinessException keyError() {
        return new BusinessException.NoStackTrace("error.property_msg_sms_key", 500);
    }
}
