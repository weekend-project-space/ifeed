package org.bitmagic.ifeed.domain.service;

import org.bitmagic.ifeed.config.CacheConfig;
import org.bitmagic.ifeed.config.properties.RssFetcherProperties;
import org.bitmagic.ifeed.domain.model.User;
import org.bitmagic.ifeed.domain.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.cache.CacheManager;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class UserServiceCacheTest {
    @Test
    void updatingAUserEvictsCachedDetailsWithoutLegacySessionInfrastructure() {
        var repository = mock(UserRepository.class);
        var original = User.builder().id(7).username("original").build();
        var updated = User.builder().id(7).username("updated").build();
        when(repository.findById(7)).thenReturn(Optional.of(original), Optional.of(updated));

        new ApplicationContextRunner()
                .withBean(UserRepository.class, () -> repository)
                .withBean(RssFetcherProperties.class, RssFetcherProperties::new)
                .withUserConfiguration(CacheConfig.class, UserService.class)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    var service = context.getBean(UserService.class);
                    var cache = context.getBean(CacheManager.class).getCache("USERS");
                    assertThat(cache).isNotNull();

                    assertThat(service.findUserById(7)).contains(original);
                    assertThat(service.findUserById(7)).contains(original);
                    verify(repository).findById(7);

                    service.updateUser(updated);

                    verify(repository).save(updated);
                    assertThat(cache.get(7)).isNull();
                    assertThat(service.findUserById(7)).contains(updated);
                    assertThat(service.findUserById(7)).contains(updated);
                    verify(repository, times(2)).findById(7);
                });
    }
}
