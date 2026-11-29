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
package com.alibaba.compileflow.examples.standalone;

import java.util.concurrent.atomic.AtomicInteger;

/** Stateless application action with a passive call counter for this executable example. */
public final class PricingService {
    private static final AtomicInteger CALLS = new AtomicInteger();

    public Integer quote(Integer units, Integer unitPriceCents, Integer discountPercent) {
        if (units < 1 || unitPriceCents < 0 || discountPercent < 0 || discountPercent > 100) {
            throw new IllegalArgumentException("Invalid quote");
        }
        CALLS.incrementAndGet();
        long subtotal = Math.multiplyExact(units.longValue(), unitPriceCents.longValue());
        return Math.toIntExact(Math.multiplyExact(subtotal, 100 - discountPercent) / 100);
    }

    static int calls() {
        return CALLS.get();
    }
}
