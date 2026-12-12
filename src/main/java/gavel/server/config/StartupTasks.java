package gavel.server.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

import gavel.server.service.AuthService;

/**
 * Runs once, right after the server has started.
 *
 * <p>Spring Boot calls {@link #run} on every bean that implements {@link ApplicationRunner} when
 * start-up has finished. Here it creates the admin account on the very first start, and warns
 * loudly if the server was started in the unsafe demo mode.
 */
@Component
public class StartupTasks implements ApplicationRunner {

	private static final Logger log = LoggerFactory.getLogger(StartupTasks.class);

	private final AuthService auth;
	private final GavelProperties props;

	public StartupTasks(AuthService auth, GavelProperties props) {
		this.auth = auth;
		this.props = props;
	}

	@Override
	public void run(ApplicationArguments args) throws Exception {
		auth.ensureAdmin(props.admin().username(), props.admin().password());
		if (props.unsafe()) {
			log.warn("UNSAFE MODE: bids run WITHOUT row locks. Classroom demo only.");
		}
		log.info("Gavel server ready");
	}
}
