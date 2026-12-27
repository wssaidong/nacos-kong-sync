package io.github.wssaidong.nacossync.naming;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.wssaidong.nacossync.domain.ServiceRef;
import io.github.wssaidong.nacossync.domain.Subscription;
import io.github.wssaidong.nacossync.domain.UpstreamConfig;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * 命名规则:默认名、归一化、截断加哈希、空段拒绝、显式名校验、两种 services 写法。
 */
class UpstreamNamingTest {

    @Test
    void defaultNameWithoutGroup() {
        assertThat(UpstreamNaming.derive("nacos-a", "public", "DEFAULT_GROUP", "demo-svc"))
                .isEqualTo("nacos.nacos-a.public.demo-svc");
    }

    @Test
    void defaultNameWithCustomGroup() {
        assertThat(UpstreamNaming.derive("nacos-a", "public", "MY_GROUP", "demo-svc"))
                .isEqualTo("nacos.nacos-a.public.my-group.demo-svc");
    }

    @Test
    void normalizesEachSegment() {
        assertThat(UpstreamNaming.derive("Nacos A", "My.Namespace", "Pay_Group", "Svc_01"))
                .isEqualTo("nacos.nacos-a.my-namespace.pay-group.svc-01");
    }

    @Test
    void trimsHyphensAtSegmentEdges() {
        assertThat(UpstreamNaming.derive("-a-", "-public-", "DEFAULT_GROUP", "-svc-"))
                .isEqualTo("nacos.a.public.svc");
    }

    @Test
    void longSegmentIsTruncatedWithStableHash() {
        String longService = "x".repeat(80) + "alpha";
        String first = UpstreamNaming.derive("reg", "public", "DEFAULT_GROUP", longService);
        String second = UpstreamNaming.derive("reg", "public", "DEFAULT_GROUP", longService);
        String label = first.substring("nacos.reg.public.".length());
        assertThat(label).hasSize(63).isNotEqualTo("x".repeat(63));
        UpstreamNaming.validateExplicit(first);
        assertThat(second).isEqualTo(first);
    }

    @Test
    void segmentThatNormalizesToEmptyIsRejected() {
        assertThatThrownBy(() -> UpstreamNaming.derive("reg", "public", "DEFAULT_GROUP", "___"))
                .isInstanceOf(NameValidationException.class);
    }

    @Test
    void explicitNamePassesKongRules() {
        UpstreamNaming.validateExplicit("my-prefix.demo-svc");
        UpstreamNaming.validateExplicit("Demo_Svc.01");
        UpstreamNaming.validateExplicit("abc.");
    }

    @Test
    void explicitNameRejectsBadInput() {
        assertThatThrownBy(() -> UpstreamNaming.validateExplicit(null)).isInstanceOf(NameValidationException.class);
        assertThatThrownBy(() -> UpstreamNaming.validateExplicit("")).isInstanceOf(NameValidationException.class);
        assertThatThrownBy(() -> UpstreamNaming.validateExplicit("demo svc"))
                .isInstanceOf(NameValidationException.class);
        assertThatThrownBy(() -> UpstreamNaming.validateExplicit("demo:8080"))
                .isInstanceOf(NameValidationException.class);
        assertThatThrownBy(() -> UpstreamNaming.validateExplicit("a..b")).isInstanceOf(NameValidationException.class);
        assertThatThrownBy(() -> UpstreamNaming.validateExplicit("svc-.demo"))
                .isInstanceOf(NameValidationException.class);
        assertThatThrownBy(() -> UpstreamNaming.validateExplicit(".-svc")).isInstanceOf(NameValidationException.class);
        assertThatThrownBy(() -> UpstreamNaming.validateExplicit("10.0.0.1"))
                .isInstanceOf(NameValidationException.class);
        assertThatThrownBy(() -> UpstreamNaming.validateExplicit("::1")).isInstanceOf(NameValidationException.class);
    }

    @Test
    void invalidIpv4ShapesAreAcceptedAsNames() {
        UpstreamNaming.validateExplicit("999.1.1.1");
        UpstreamNaming.validateExplicit("10.0.0.256");
    }

    @Test
    void isToolOwnedRequiresNacosPrefixAndServiceSegment() {
        assertThat(UpstreamNaming.isToolOwned("nacos.nacos-a.public.demo-svc")).isTrue();
        assertThat(UpstreamNaming.isToolOwned("nacos.nacos-a.public.my-group.demo-svc"))
                .isTrue();
        assertThat(UpstreamNaming.isToolOwned("nacos.nacos-a.public")).isFalse();
        assertThat(UpstreamNaming.isToolOwned("other.nacos-a.public.demo-svc")).isFalse();
        assertThat(UpstreamNaming.isToolOwned("existing.upstream")).isFalse();
        assertThat(UpstreamNaming.isToolOwned("NACOS.nacos-a.public.demo-svc")).isFalse();
        assertThat(UpstreamNaming.isToolOwned(null)).isFalse();
    }

    @Test
    void resolvesMixedServiceWritings() {
        Subscription subscription = new Subscription(
                "demo",
                "kong-a",
                "reg-a",
                "public",
                "DEFAULT_GROUP",
                List.of(ServiceRef.of("demo-svc"), new ServiceRef("user-svc", "my-prefix.user-svc")),
                false,
                UpstreamConfig.EMPTY,
                300,
                true);
        Map<String, String> resolved = ServiceUpstreams.resolve(subscription, "reg-a");
        assertThat(resolved)
                .containsEntry("demo-svc", "nacos.reg-a.public.demo-svc")
                .containsEntry("user-svc", "my-prefix.user-svc");
    }

    @Test
    void rejectsDuplicateUpstreamInOneSubscription() {
        Subscription subscription = new Subscription(
                "demo",
                "kong-a",
                "reg-a",
                "public",
                "DEFAULT_GROUP",
                List.of(new ServiceRef("a", "same-name"), new ServiceRef("b", "same-name")),
                false,
                UpstreamConfig.EMPTY,
                300,
                true);
        assertThatThrownBy(() -> ServiceUpstreams.resolve(subscription, "reg-a"))
                .isInstanceOf(NameValidationException.class);
    }

    @Test
    void rejectsDuplicatedService() {
        Subscription subscription = new Subscription(
                "demo",
                "kong-a",
                "reg-a",
                "public",
                "DEFAULT_GROUP",
                List.of(ServiceRef.of("a"), ServiceRef.of("a")),
                false,
                UpstreamConfig.EMPTY,
                300,
                true);
        assertThatThrownBy(() -> ServiceUpstreams.resolve(subscription, "reg-a"))
                .isInstanceOf(NameValidationException.class);
    }
}
