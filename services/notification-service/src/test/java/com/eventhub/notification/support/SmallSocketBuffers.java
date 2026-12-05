package com.eventhub.notification.support;

import io.netty.channel.ChannelOption;
import org.springframework.boot.reactor.netty.NettyServerCustomizer;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;

/**
 * Shrinks the send buffer of every connection the server accepts, so a client that does not read
 * fills the path to it with a few kilobytes instead of whatever the operating system would have
 * granted. The system may round the value up or ignore it (Windows does so for some sizes): the
 * tests that use it assert properties, never a count of events.
 */
@TestConfiguration(proxyBeanMethods = false)
public class SmallSocketBuffers {

  public static final int SEND_BUFFER_BYTES = 1024;

  @Bean
  NettyServerCustomizer smallSendBuffer() {
    return server -> server.childOption(ChannelOption.SO_SNDBUF, SEND_BUFFER_BYTES);
  }
}
