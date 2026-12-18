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

import java.lang.annotation.Annotation;
import java.lang.reflect.AnnotatedElement;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import jakarta.enterprise.inject.spi.CDI;

import org.apache.commons.lang3.tuple.Pair;
import org.hibernate.StatelessSession;
import org.hibernate.engine.spi.SharedSessionContractImplementor;
import org.hibernate.event.spi.PreInsertEvent;
import org.hibernate.event.spi.PreInsertEventListener;
import org.hibernate.event.spi.PreUpdateEvent;
import org.hibernate.event.spi.PreUpdateEventListener;
import org.hibernate.event.spi.PreUpsertEvent;
import org.hibernate.event.spi.PreUpsertEventListener;

import hu.icellmobilsoft.coffee.model.base.AbstractProvider;
import hu.icellmobilsoft.coffee.model.base.annotation.CreatedBy;
import hu.icellmobilsoft.coffee.model.base.annotation.ModifiedBy;
import hu.icellmobilsoft.coffee.model.base.exception.ProviderException;
import hu.icellmobilsoft.coffee.model.base.javatime.annotation.CreatedOn;
import hu.icellmobilsoft.coffee.model.base.javatime.annotation.ModifiedOn;
import hu.icellmobilsoft.coffee.model.base.javatime.listener.TimestampsProvider;

/**
 * Writes the audit values of the entities saved by a {@link StatelessSession} (e.g. Jakarta Data {@code @Insert}, {@code @Update}, {@code @Save})
 * into the persisted state. Registered by {@link AuditIntegrator}.
 * <p>
 * The JPA callbacks ({@link AuditProvider}, {@link TimestampsProvider}) run on insert and update too, but after the state was read, so the values
 * they set are only copied into the state. {@code @Save} runs no callback, there the values are set here.
 *
 * @author kornel.danko
 * @since 4.0.0
 */
public class StatelessAuditListener extends AbstractProvider implements PreInsertEventListener, PreUpdateEventListener, PreUpsertEventListener {

    private final TimestampsProvider timestampsProvider = new TimestampsProvider();

    private AuditProvider auditProvider;

    /**
     * Default constructor, constructs a new object.
     */
    public StatelessAuditListener() {
        super();
    }

    /**
     * Returns the {@link AuditProvider} instance, lazily initialized via CDI if not already set.
     *
     * @return the {@link #auditProvider} instance
     */
    protected AuditProvider getAuditProvider() {
        if (auditProvider == null) {
            auditProvider = CDI.current().select(AuditProvider.class).get();
        }
        return auditProvider;
    }

    @Override
    public boolean onPreInsert(PreInsertEvent event) {
        if (isStateless(event.getSession())) {
            syncState(event.getEntity(), event.getState(), event.getPersister().getPropertyNames());
        }
        return false;
    }

    @Override
    public boolean onPreUpdate(PreUpdateEvent event) {
        if (isStateless(event.getSession())) {
            syncState(event.getEntity(), event.getState(), event.getPersister().getPropertyNames());
        }
        return false;
    }

    /**
     * {@code @Save}: the existence of the row is not known, so an entity with a filled creation property is handled as an update, otherwise as an
     * insert.
     */
    @Override
    public boolean onPreUpsert(PreUpsertEvent event) {
        if (isStateless(event.getSession())) {
            Object entity = event.getEntity();
            Object[] state = event.getState();
            String[] propertyNames = event.getPersister().getPropertyNames();
            if (hasCreationValue(entity, state, propertyNames)) {
                update(entity, state, propertyNames);
            } else {
                persist(entity, state, propertyNames);
            }
        }
        return false;
    }

    private boolean isStateless(SharedSessionContractImplementor session) {
        return session instanceof StatelessSession;
    }

    private void persist(Object entity, Object[] state, String[] propertyNames) {
        timestampsProvider.prePersist(entity);
        getAuditProvider().prePersist(entity);
        syncState(entity, state, propertyNames);
    }

    private void update(Object entity, Object[] state, String[] propertyNames) {
        timestampsProvider.preUpdate(entity);
        getAuditProvider().preUpdate(entity);
        syncState(entity, state, propertyNames);
    }

    private boolean hasCreationValue(Object entity, Object[] state, String[] propertyNames) {
        Set<String> creationProperties = getPropertyNames(entity.getClass(), CreatedOn.class, CreatedBy.class);
        for (int i = 0; i < propertyNames.length; i++) {
            if (creationProperties.contains(propertyNames[i]) && state[i] != null) {
                return true;
            }
        }
        return false;
    }

    private void syncState(Object entity, Object[] state, String[] propertyNames) {
        Set<String> auditProperties = getAuditPropertyNames(entity.getClass());
        for (int i = 0; i < propertyNames.length; i++) {
            if (auditProperties.contains(propertyNames[i])) {
                state[i] = readProperty(entity, propertyNames[i]);
            }
        }
    }

    private Set<String> getAuditPropertyNames(Class<?> entityClass) {
        return getPropertyNames(entityClass, CreatedOn.class, ModifiedOn.class, CreatedBy.class, ModifiedBy.class);
    }

    @SafeVarargs
    private Set<String> getPropertyNames(Class<?> entityClass, Class<? extends Annotation>... annotations) {
        Set<String> names = new HashSet<>();
        Pair<List<Field>, List<Method>> pair = getAllFieldsAndMethods(entityClass);
        List<Field> allFields = pair.getLeft();
        for (Field field : allFields) {
            if (isAnnotated(field, annotations)) {
                names.add(field.getName());
            }
        }
        for (Method method : pair.getRight()) {
            if (isAnnotated(method, annotations)) {
                names.add(getFieldByMethod(method, allFields).getName());
            }
        }
        return names;
    }

    private boolean isAnnotated(AnnotatedElement element, Class<? extends Annotation>[] annotations) {
        for (Class<? extends Annotation> annotation : annotations) {
            if (element.isAnnotationPresent(annotation)) {
                return true;
            }
        }
        return false;
    }

    private Object readProperty(Object entity, String propertyName) {
        Class<?> clazz = entity.getClass();
        while (clazz != null && clazz != Object.class) {
            try {
                Field field = clazz.getDeclaredField(propertyName);
                field.setAccessible(true);
                return field.get(entity);
            } catch (NoSuchFieldException e) {
                clazz = clazz.getSuperclass();
            } catch (IllegalAccessException e) {
                throw new ProviderException("Failed to read property [" + propertyName + "] of entity [" + entity.getClass() + "]: "
                        + e.getLocalizedMessage(), e);
            }
        }
        throw new ProviderException("Property [" + propertyName + "] not found on entity [" + entity.getClass() + "]");
    }
}
