package io.github.wssaidong.nacossync.kong;

/**
 * Kong 返回 409:两步之间别人写入了同一条记录,由调用方重读列表再重试。
 */
public class KongConflictException extends KongRequestException {

    public KongConflictException(String message) {
        super(message);
    }
}
