package gavel.server;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * <b>Run THIS class to start the Gavel server</b> (Run As &gt; Java Application).
 * It listens on http://localhost:8080 for the REST API and the live WebSocket.
 *
 * <h2>What the annotations do</h2>
 * <ul>
 *   <li>{@code @SpringBootApplication} combines three things:
 *     <ul>
 *       <li>{@code @Configuration}: this class may declare beans;</li>
 *       <li>{@code @ComponentScan}: Spring searches this package ({@code gavel.server}) and its
 *           sub-packages for classes marked {@code @Service}, {@code @Repository},
 *           {@code @Component}, {@code @RestController} and {@code @Configuration}, creates one
 *           object (a "bean") of each, and connects them through their constructors. This is
 *           <b>dependency injection</b>: no class creates the objects it depends on.
 *           (The JavaFX client lives in {@code gavel.client}, outside this package, so Spring
 *           never touches it.)</li>
 *       <li>{@code @EnableAutoConfiguration}: Spring Boot sees an embedded web server, Jackson and
 *           WebSocket support on the classpath and configures them with sensible defaults.</li>
 *     </ul>
 *   </li>
 *   <li>{@code @EnableScheduling}: makes {@code @Scheduled} methods run on a timer
 *       ({@link gavel.server.config.AuctionCloser}).</li>
 *   <li>{@code @ConfigurationPropertiesScan}: finds {@link gavel.server.config.GavelProperties}
 *       and fills it from application.properties.</li>
 * </ul>
 *
 * <p>Spring handles the plumbing (HTTP parsing, thread pool, JSON). Everything that makes
 * Gavel correct (SQL, row locks, transactions, escrow, settlement, live events) is ordinary
 * Java in this project, in {@code gavel.server.db} and {@code gavel.server.service}.
 *
 * <p>Program argument {@code --gavel.unsafe=true} starts the classroom demo WITHOUT row locks.
 */
@SpringBootApplication
@EnableScheduling
@ConfigurationPropertiesScan
public class GavelServerApplication {

	public static void main(String[] args) {
		SpringApplication.run(GavelServerApplication.class, args);
	}
}
