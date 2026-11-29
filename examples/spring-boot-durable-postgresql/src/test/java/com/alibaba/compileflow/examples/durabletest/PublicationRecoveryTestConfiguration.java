/*
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.alibaba.compileflow.examples.durabletest;

import com.alibaba.compileflow.durable.spi.admission.DurableVersionDefinitionSource;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.examples.durable.PublicationService;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

/**
 * Test-only fault injection in the new deployment; application beans have no failure switches.
 */
@TestConfiguration(proxyBeanMethods = false)
public class PublicationRecoveryTestConfiguration {
    @Bean
    @Primary
    UnavailableDefinitions unavailableRecoveryDefinitions() {
        return new UnavailableDefinitions();
    }

    @Bean
    static BeanPostProcessor loseTheFirstPublishReply(BeanFactory beans) {
        return new BeanPostProcessor() {
            @Override
            public Object postProcessAfterInitialization(Object bean, String beanName) {
                if ("publicationService".equals(beanName)) {
                    return new LostReplyPublicationService(beans.getBean(DataSource.class));
                }
                return bean;
            }
        };
    }

    public static final class UnavailableDefinitions implements DurableVersionDefinitionSource {
        private final AtomicInteger requests = new AtomicInteger();

        @Override
        public Optional<VersionDefinition> find(ProcessRef.Version version) {
            requests.incrementAndGet();
            throw new IllegalStateException("Admission definition source is unavailable in the recovery deployment");
        }

        public int requests() {
            return requests.get();
        }
    }

    public static final class LostReplyPublicationService extends PublicationService {
        private final AtomicInteger draftAttempts = new AtomicInteger();
        private final AtomicInteger publishAttempts = new AtomicInteger();
        private final Set<String> publishEffectIds = ConcurrentHashMap.newKeySet();

        LostReplyPublicationService(DataSource dataSource) {
            super(dataSource);
        }

        @Override
        public String draft(String submittedText, String effectId) {
            draftAttempts.incrementAndGet();
            return super.draft(submittedText, effectId);
        }

        @Override
        public String publish(String draft, String effectId) {
            publishEffectIds.add(effectId);
            String published = super.publish(draft, effectId);
            if (publishAttempts.incrementAndGet() == 1) {
                throw new IllegalStateException("Simulated lost reply after the publication committed");
            }
            return published;
        }

        public int draftAttempts() {
            return draftAttempts.get();
        }

        public int publishAttempts() {
            return publishAttempts.get();
        }

        public Set<String> publishEffectIds() {
            return Set.copyOf(publishEffectIds);
        }
    }
}
