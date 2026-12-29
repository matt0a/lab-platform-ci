package gy.gov.moh.nphrl.labplatform.files.internal;

import gy.gov.moh.nphrl.labplatform.files.ObjectStore;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;

/**
 * The file store's wiring (plan M2.13): its settings, and the default adapter, created only when
 * {@code labplatform.files.root} is set. Without it the application starts with no {@link ObjectStore} bean; nothing
 * uses one in stage M2, and the first consumer (stage 5) requires the setting.
 *
 * <p><b>Never postponed</b> (the rule of plan Amendment 21, applied when unit M2-U5 was laid onto its branch). Creating
 * the adapter is the check of the folder: every refusal of {@link FilesRootRefusedException} is thrown there. With
 * {@code spring.main.lazy-initialization=true}, Spring Boot makes every bean lazy unless something keeps it eager, and
 * in stage M2 no bean depends on the adapter, so a refused folder would not stop the start at all. Two independent
 * means keep the check at start, before the web server listens:
 *
 * <ul>
 *   <li>{@code @Lazy(false)} on the adapter's bean method: Spring Boot's
 *       {@code LazyInitializationBeanFactoryPostProcessor} leaves alone a bean definition whose laziness is already
 *       set;
 *   <li>{@link SmartInitializingSingleton} on this class, which the same post-processor always keeps eager: its
 *       callback, at the end of singleton pre-instantiation, creates every {@link ObjectStore} bean that is not
 *       created yet.
 * </ul>
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(FilesProperties.class)
class FilesConfiguration implements SmartInitializingSingleton {

    private final ObjectProvider<ObjectStore> stores;

    FilesConfiguration(ObjectProvider<ObjectStore> stores) {
        this.stores = stores;
    }

    @Bean
    @Lazy(false)
    @ConditionalOnProperty(prefix = "labplatform.files", name = "root")
    ObjectStore objectStore(FilesProperties properties) {
        return new FilesystemObjectStore(properties.rootPath());
    }

    /**
     * Creates the adapter if lazy initialisation left it uncreated, so that a refused folder stops the start (see the
     * class comment). Without the setting there is no adapter and nothing happens.
     */
    @Override
    public void afterSingletonsInstantiated() {
        stores.orderedStream().forEach(store -> {});
    }
}
