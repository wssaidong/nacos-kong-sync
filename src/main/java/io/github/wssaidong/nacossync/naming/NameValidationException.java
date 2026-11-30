package io.github.wssaidong.nacossync.naming;

/**
 * 名字不合法。管理面以后把它映射成 400。
 */
public class NameValidationException extends RuntimeException {

    public NameValidationException(String message) {
        super(message);
    }
}
