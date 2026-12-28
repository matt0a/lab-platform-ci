/**
 * AI provider port (plan M2.14, stage M2 "portability seams"): only the interface through which the platform would ask
 * an AI service a question, so that the provider could later change with the hosting target without any other module
 * changing.
 *
 * <ul>
 *   <li><b>The assistant is shelved (D110).</b> This module holds the port and nothing else: no adapter, no dependency,
 *       no property and no bean. Nothing in the application can contact an AI service ({@code NoAiServiceInMvpTest},
 *       {@code EnvironmentAiKeyIT}). Any adapter needs the Director's approval (D45) and a plan of its own, reviewed
 *       before it is built.
 *   <li><b>Public API.</b> {@link gy.gov.moh.nphrl.labplatform.ai.AiProvider} (the port),
 *       {@link gy.gov.moh.nphrl.labplatform.ai.AiRequest} and {@link gy.gov.moh.nphrl.labplatform.ai.AiReply}. Names are
 *       provider-neutral. There is no {@code internal} package and no implementation of the port in main sources
 *       ({@code PortabilityArchitectureTest}); tests use a scripted adapter only, and no test contacts an AI service.
 *   <li><b>Privacy.</b> A request carries a question and aggregate figures only: never a patient identifier (patient
 *       code, accession number), a name or a single record, with small counts suppressed. Neither record prints its
 *       text in {@code toString()}.
 * </ul>
 *
 * <p>The module depends on no other module.
 */
@ApplicationModule(
        displayName = "AI provider port",
        allowedDependencies = {})
package gy.gov.moh.nphrl.labplatform.ai;

import org.springframework.modulith.ApplicationModule;
