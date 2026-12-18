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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.Date;

import org.hibernate.engine.spi.SessionImplementor;
import org.hibernate.event.spi.PreInsertEvent;
import org.hibernate.event.spi.PreUpdateEvent;
import org.hibernate.event.spi.PreUpsertEvent;
import org.hibernate.internal.StatelessSessionImpl;
import org.hibernate.persister.entity.EntityPersister;
import org.jboss.weld.junit5.EnableWeld;
import org.jboss.weld.junit5.WeldInitiator;
import org.jboss.weld.junit5.WeldSetup;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import hu.icellmobilsoft.coffee.model.base.DefaultImplAbstractIdentifiedAuditEntity;
import jakarta.enterprise.context.RequestScoped;
import jakarta.enterprise.inject.spi.BeanManager;

/**
 * Testing StatelessAuditListener class
 *
 * @author kornel.danko
 * @since 4.0.0
 */
@EnableWeld
@Tag("weld")
@DisplayName("Testing StatelessAuditListener class")
class StatelessAuditListenerTest {

    private static final String[] PROPERTY_NAMES = { "version", "creationDate", "modificationDate", "creatorUser", "modifierUser" };

    @WeldSetup
    public WeldInitiator weld = WeldInitiator.from(AuditProvider.class, BeanManager.class, UserProvider.class).activate(RequestScoped.class).build();

    private final StatelessAuditListener listener = new StatelessAuditListener();

    private EntityPersister persister;

    @BeforeEach
    void setUp() {
        persister = mock(EntityPersister.class);
        when(persister.getPropertyNames()).thenReturn(PROPERTY_NAMES);
    }

    @Test
    @DisplayName("stateless insert copies the values set by the JPA callback into the state")
    void insert() {
        DefaultImplAbstractIdentifiedAuditEntity entity = new DefaultImplAbstractIdentifiedAuditEntity();
        Date created = new Date(1000L);
        entity.setCreationDate(created);
        entity.setCreatorUser("creator");
        Object[] state = new Object[PROPERTY_NAMES.length];
        PreInsertEvent event = mock(PreInsertEvent.class);
        when(event.getSession()).thenReturn(mock(StatelessSessionImpl.class));
        when(event.getEntity()).thenReturn(entity);
        when(event.getState()).thenReturn(state);
        when(event.getPersister()).thenReturn(persister);

        listener.onPreInsert(event);

        assertEquals(created, state[1]);
        assertEquals("creator", state[3]);
        // the values are not recalculated
        assertEquals(created, entity.getCreationDate());
        assertEquals("creator", entity.getCreatorUser());
    }

    @Test
    @DisplayName("stateless update copies the values set by the JPA callback into the state")
    void update() {
        DefaultImplAbstractIdentifiedAuditEntity entity = new DefaultImplAbstractIdentifiedAuditEntity();
        Date modified = new Date(2000L);
        entity.setModificationDate(modified);
        entity.setModifierUser("modifier");
        Object[] state = new Object[PROPERTY_NAMES.length];
        PreUpdateEvent event = mock(PreUpdateEvent.class);
        when(event.getSession()).thenReturn(mock(StatelessSessionImpl.class));
        when(event.getEntity()).thenReturn(entity);
        when(event.getState()).thenReturn(state);
        when(event.getPersister()).thenReturn(persister);

        listener.onPreUpdate(event);

        assertEquals(modified, state[2]);
        assertEquals("modifier", state[4]);
        assertEquals(modified, entity.getModificationDate());
        assertEquals("modifier", entity.getModifierUser());
    }

    @Test
    @DisplayName("upsert of an entity without creation values is handled as an insert")
    void upsertNew() {
        DefaultImplAbstractIdentifiedAuditEntity entity = new DefaultImplAbstractIdentifiedAuditEntity();
        Object[] state = new Object[PROPERTY_NAMES.length];

        listener.onPreUpsert(upsertEvent(entity, state));

        assertNotNull(state[1]);
        assertEquals(UserProvider.DEFAULT_SYSTEM_USER, state[3]);
        assertNull(state[2]);
        assertNull(state[4]);
    }

    @Test
    @DisplayName("upsert of an entity with creation values is handled as an update")
    void upsertExisting() {
        DefaultImplAbstractIdentifiedAuditEntity entity = new DefaultImplAbstractIdentifiedAuditEntity();
        Date created = new Date(1000L);
        entity.setCreationDate(created);
        entity.setCreatorUser("creator");
        Object[] state = { 0L, created, null, "creator", null };

        listener.onPreUpsert(upsertEvent(entity, state));

        assertEquals(created, entity.getCreationDate());
        assertEquals("creator", state[3]);
        assertNotNull(state[2]);
        assertEquals(UserProvider.DEFAULT_SYSTEM_USER, state[4]);
    }

    @Test
    @DisplayName("stateful session events are ignored")
    void statefulIgnored() {
        DefaultImplAbstractIdentifiedAuditEntity entity = new DefaultImplAbstractIdentifiedAuditEntity();
        Object[] state = new Object[PROPERTY_NAMES.length];
        PreInsertEvent event = mock(PreInsertEvent.class);
        when(event.getSession()).thenReturn(mock(SessionImplementor.class));
        when(event.getEntity()).thenReturn(entity);
        when(event.getState()).thenReturn(state);
        when(event.getPersister()).thenReturn(persister);

        listener.onPreInsert(event);

        assertNull(entity.getCreationDate());
        assertNull(state[1]);
    }

    private PreUpsertEvent upsertEvent(Object entity, Object[] state) {
        PreUpsertEvent event = mock(PreUpsertEvent.class);
        when(event.getSession()).thenReturn(mock(StatelessSessionImpl.class));
        when(event.getEntity()).thenReturn(entity);
        when(event.getState()).thenReturn(state);
        when(event.getPersister()).thenReturn(persister);
        return event;
    }
}
