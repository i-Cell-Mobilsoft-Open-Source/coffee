/*-
 * #%L
 * Coffee
 * %%
 * Copyright (C) 2020 i-Cell Mobilsoft Zrt.
 * %%
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * 
 *      http://www.apache.org/licenses/LICENSE-2.0
 * 
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 * #L%
 */
package hu.icellmobilsoft.coffee.model.base.audit;

import org.hibernate.boot.Metadata;
import org.hibernate.boot.spi.BootstrapContext;
import org.hibernate.engine.spi.SessionFactoryImplementor;
import org.hibernate.event.service.spi.EventListenerRegistry;
import org.hibernate.event.spi.EventType;
import org.hibernate.integrator.spi.Integrator;

/**
 * Registers the {@link StatelessAuditListener} before the other (e.g. Bean Validation) listeners, so the audit properties are set before the
 * validation. Discovered by Hibernate through {@code META-INF/services/org.hibernate.integrator.spi.Integrator}.
 *
 * @author kornel.danko
 * @since 4.0.0
 */
public class AuditIntegrator implements Integrator {

    /**
     * Default constructor, constructs a new object.
     */
    public AuditIntegrator() {
        super();
    }

    @Override
    public void integrate(Metadata metadata, BootstrapContext bootstrapContext, SessionFactoryImplementor sessionFactory) {
        EventListenerRegistry registry = sessionFactory.getServiceRegistry().requireService(EventListenerRegistry.class);
        StatelessAuditListener listener = new StatelessAuditListener();
        registry.prependListeners(EventType.PRE_INSERT, listener);
        registry.prependListeners(EventType.PRE_UPDATE, listener);
        registry.prependListeners(EventType.PRE_UPSERT, listener);
    }
}
