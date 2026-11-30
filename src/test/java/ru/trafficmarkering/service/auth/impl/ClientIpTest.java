package ru.trafficmarkering.service.auth.impl;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import static org.assertj.core.api.Assertions.assertThat;

class ClientIpTest {

    @AfterEach
    void clearContext() {
        RequestContextHolder.resetRequestAttributes();
    }

    private static MockHttpServletRequest request(String remoteAddr, String... forwardedFor) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr(remoteAddr);
        for (String header : forwardedFor) {
            request.addHeader(ClientIp.FORWARDED_FOR, header);
        }
        return request;
    }

    @Test
    void takesAddressAppendedByRailwayEdgeAndIgnoresSpoofedPrefix() {
        // Клиент прислал свой X-Forwarded-For, edge дописал настоящий адрес, Caddy — адрес edge,
        // к бэку пришёл гейтвей по приватной сети
        String ip = ClientIp.of(request("fd12:3456:789a::1", "6.6.6.6, 203.0.113.7, 100.64.0.5"));

        assertThat(ip).isEqualTo("203.0.113.7");
    }

    @Test
    void directPublicPeerWinsOverAnyHeader() {
        assertThat(ClientIp.of(request("198.51.100.4", "6.6.6.6"))).isEqualTo("198.51.100.4");
        assertThat(ClientIp.of(request("198.51.100.4"))).isEqualTo("198.51.100.4");
    }

    @Test
    void onlyInternalAddressesMeanUnknownClient() {
        assertThat(ClientIp.of(request("127.0.0.1"))).isNull();
        assertThat(ClientIp.of(request("172.17.0.1", "10.0.0.5, 192.168.1.2"))).isNull();
        assertThat(ClientIp.of(request("::1"))).isNull();
    }

    @Test
    void garbageWhereProxyAddressIsExpectedIsNotGuessed() {
        assertThat(ClientIp.of(request("100.64.0.5", "evil.example.com"))).isNull();
        assertThat(ClientIp.of(request("100.64.0.5", "999.1.1.1"))).isNull();
        assertThat(ClientIp.of(request("100.64.0.5", ""))).isNull();
    }

    @Test
    void readsEveryHeaderLineInOrder() {
        String ip = ClientIp.of(request("fd12::1", "6.6.6.6", "203.0.113.7, 100.127.255.254"));

        assertThat(ip).isEqualTo("203.0.113.7");
    }

    @Test
    void understandsPortsAndBrackets() {
        assertThat(ClientIp.of(request("100.64.0.5", "203.0.113.7:51234"))).isEqualTo("203.0.113.7");
        assertThat(ClientIp.of(request("100.64.0.5", "[2001:db8:1:2::7]"))).isEqualTo("2001:db8:1:2:0:0:0:0/64");
    }

    @Test
    void groupsIpv6ClientsBySubscriberNetwork() {
        String first = ClientIp.of(request("100.64.0.5", "2001:db8:1:2:aaaa::1"));
        String second = ClientIp.of(request("100.64.0.5", "2001:db8:1:2:bbbb::2"));
        String other = ClientIp.of(request("100.64.0.5", "2001:db8:1:3::1"));

        assertThat(first).isEqualTo(second).isEqualTo("2001:db8:1:2:0:0:0:0/64");
        assertThat(other).isNotEqualTo(first);
    }

    @Test
    void cgnatOfRailwayEdgeIsInternalButNeighbourRangesAreNot() {
        assertThat(ClientIp.of(request("100.64.0.1"))).isNull();
        assertThat(ClientIp.of(request("100.127.0.1"))).isNull();
        assertThat(ClientIp.of(request("100.128.0.1"))).isEqualTo("100.128.0.1");
        assertThat(ClientIp.of(request("100.63.255.255"))).isEqualTo("100.63.255.255");
    }

    @Test
    void currentReadsRequestOfThisThread() {
        assertThat(ClientIp.current()).isNull();

        RequestContextHolder.setRequestAttributes(
                new ServletRequestAttributes(request("fd12::1", "203.0.113.7, 100.64.0.5")));

        assertThat(ClientIp.current()).isEqualTo("203.0.113.7");
    }
}
