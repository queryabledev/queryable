package it.ness.queryable.plugin.migrate;

import org.apache.maven.plugin.AbstractMojo;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugins.annotations.Mojo;
import org.apache.maven.plugins.annotations.Parameter;
import org.apache.maven.project.MavenProject;

import java.io.IOException;

/**
 * Inspects a project before migrating to the Quarkus Queryable extension.
 */
@Mojo(name = "migrate", requiresProject = true, requiresDirectInvocation = true, threadSafe = true)
public class MigrateMojo extends AbstractMojo {
    @Parameter(defaultValue = "${project}", readonly = true, required = true)
    private MavenProject project;

    /** Apply the migration after preparing all changes. */
    @Parameter(property = "migrate.apply", defaultValue = "false")
    private boolean apply;

    @Override
    public void execute() throws MojoExecutionException {
        if (project == null || project.getFile() == null) {
            throw new MojoExecutionException("Migration requires a Maven project with a POM file.");
        }
        try {
            if (apply) {
                V3Migration.Plan plan = V3Migration.prepare(project);
                for (String warning : plan.warnings()) getLog().warn(warning);
                plan.apply();
                getLog().warn("Experimental migration applied to " + plan.changes().size()
                        + " files. Compile and compare behavior before deploying.");
                return;
            }
            MigrationAnalysis analysis = MigrationAnalysis.inspect(project);
            for (String line : analysis.lines()) {
                getLog().info(line);
            }
            getLog().warn("Analysis only: no files were changed and migration compatibility is not guaranteed.");
        } catch (IOException | IllegalArgumentException e) {
            throw new MojoExecutionException("Migration failed: " + e.getMessage(), e);
        }
    }
}
