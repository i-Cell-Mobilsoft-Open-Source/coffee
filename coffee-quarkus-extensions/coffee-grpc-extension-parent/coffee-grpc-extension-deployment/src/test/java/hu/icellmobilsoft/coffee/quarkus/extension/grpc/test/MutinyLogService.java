/*-
 * #%L
 * Coffee
 * %%
 * Copyright (C) 2020 - 2026 i-Cell Mobilsoft Zrt.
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
package hu.icellmobilsoft.coffee.quarkus.extension.grpc.test;

import hu.icellmobilsoft.coffee.quarkus.extension.grpc.mutinylog.MutinyLog;
import hu.icellmobilsoft.coffee.quarkus.extension.grpc.mutinylog.Note;
import hu.icellmobilsoft.coffee.rest.log.annotation.LogSpecifier;
import io.quarkus.grpc.GrpcService;
import io.smallrye.mutiny.Uni;

/** Quarkus generated Mutiny service form: the framework wraps this class in a generated bean. */
@GrpcService
public class MutinyLogService implements MutinyLog {

    @Override
    public Uni<Note> plain(Note request) {
        return Uni.createFrom().item(request);
    }

    @Override
    @LogSpecifier(noLog = true)
    public Uni<Note> secret(Note request) {
        return Uni.createFrom().item(request);
    }

    @Override
    @LogSpecifier(maxEntityLogSize = 30)
    public Uni<Note> limited(Note request) {
        return Uni.createFrom().item(request);
    }
}
