# STRAIT

STRAIT is an automated software reliability analysis tool that works from the command line.
It can be used to fit software reliability growth models onto software project time - cumulative issue amount data.

The tool accepts software project issue report data as input.
Currently GitHub, Jira and Bugzilla issues are supported.

Reliability analysis reports are produced as output.

STRAIT was proposed in paper http://dx.doi.org/10.1109/MSR.2019.00025 on *2021 IEEE/ACM 18th International Conference on Mining Software Repositories (MSR)*
The tool was developed by Radoslaw Micko as part of his [**Bachelor's thesis**](https://is.muni.cz/th/a2htp/) and extended in his Master's thesis.
The tool was later extended and refactored by Valtteri Valtonen as part of his Master's thesis.
This is the two times extended and refactored version of STRAIT.

## Building the tool

In order to use STRAIT, you need to build the .jar file from the project source code.
This can be done using the Maven package action.

For a native installation, use the dependency versions below. For the
containerized setup, see [Docker](#docker).

* Java JDK version 21: [https://www.java.com/en/](https://www.java.com/en/)
* R Project, version 4.4.1: [https://cloud.r-project.org/](https://cloud.r-project.org/)
* Apache Derby DB, version 10.16.1.1: [https://db.apache.org/derby](https://db.apache.org/derby/papers/DerbyTut/install_software.html#derby)

The tool has been tested to work with the versions mentioned above, but the version requirements may not be absolute.

Follow the following installation and running instructions for the dependencies:

**Installation for MS Windows**

1. If Java is not installed, run the Java installer
2. Append Java bin directory to the environment PATH variable (e.g., C:\Program FilesJava\jdk1.8.0\_171\bin)
3. If R Project is not installed, run the installer
4. Run the R.exe (as administrator) and in the console, install the packages: 
    * install.packages("rJava")
    * install.packages("nls2")
    * install.packages("broom")
    * install.packages("statforbiology")
5. Set the environment variables for R Project:
    *  R_HOME=Path-to-R-install-directory (e.g., R_HOME=C:\Program Files\R-3.5.)
    *  path=R_HOME\bin\x64
    *  path=R_HOME\library\rJava\libs\x64
    *  path=R_HOME\library\rJava\jri\x64
6. Make sure Apache Derby client server is running or run - *startNetworkServer.bat* (not necessary if you are using the docker setup)

If 32-bit operating system is used the *\x64* part should be replaced with *\i386*.

**Installation for Unix**

The Unix installation assumes that the Aptitude package
manager is available. The following commands should be
executed via terminal:

1. sudo apt-get install default-jdk
2. sudo apt install dirmngr apt-transport-https ca-certificates software-properties-common gnupg2
3. sudo apt-key adv --keyserver keyserver.ubuntu.com --recv-key 'E298A3A825C0D65DFD57CBB651716619E084DAB9'
4. sudo add-apt-repository 'deb https://cloud.r-project.org/bin/linux/ubuntu jammy-cran40/'
5. sudo apt update
6. sudo apt install r-base
7. sudo -i R
    * install.packages("rJava")
    * install.packages("nls2")
    * install.packages("broom")
    * install.packages("statforbiology")
8. Set the R_HOME variable
9. Make sure Apache Derby client server is running or run - *startNetworkServer* (not necessary if you are using the docker setup)

Once the instructions above are completed, 
you may add a git_hub_authentication_file.properties file to the project folder.
This file should include your Github credentials as well as the Github api token that starts with ghp_ .
It should look something like this:
```
name=my_github_name
password=my_github_password
token=ghp_XXXX...
```

At this point, the Maven package action should complete. 
The resulting .jar file can be used to perform reliability analysis. 
You may need to edit your Java VM options, if an JRI not found error appears. The option for this is 
```-Djava.library.path="/Library/Frameworks/R.framework/Resources/library/rJava/jri/"``` on a Mac computer.

>Performing the build process is probably simplest by using IntelliJ Idea Community edition. 
>The IDE offers Maven integration, and allows running the STRAIT Core class directly without the package action.
> STRAIT usage options can then be provided in the run configuration.

## Usage

The tool can be executed from command-line by running:

```java -jar strait.jar [OPTIONS]```

An overview of command-line options is in Table - options. The tool also prints a
list of all options if no argument is provided. The help can be accessed by running:

```java -jar strait.jar --help```

A simple execution of the tool to evaluate the testify
project hosted at GitHub may look like:

```java -jar strait.jar -url https://github.com/stretchr/testify -e -fde -fc -fdu -ft 2018-01-01T00:00:00 2021-01-01T00:00:00```

> With the *-url* option, it specifies the location of the project.  The option *-e* starts the execution of the SRGM analysis. No specific models are selected, so all the available SRGMs will be applied. The *-fde* will filter only defects from issue reports. With the option *-fc*, closed issues are only concidered. The *-fdu* option filters out duplicated issues. Furthermore, with *-ft* it limits the time period for which issue reports will be considered.

For a complete neural analysis example, see [One-off analyses](#one-off-analyses)
under Docker. A local STRAIT installation can also use a running
[prediction API](api/README.md#running).

## Run modes

This version of STRAIT supports several different run modes. 
Included are a batch analysis mode, 
a single project analysis mode, 
a snapshot analysis mode as well as some informative modes.

### Single project analysis mode

This analysis mode allows you to perform reliability analysis on a single project.
This mode is used when the -url option is applied. 

For example ```java -jar strait.jar -url https://github.com/stretchr/testify -e -fde -fc -fdu -ft 2018-01-01T00:00:00 2021-01-01T00:00:00```.

This performs reliability analysis for the single project. 
A HTML report file is produced as output.
You may also specify Bugzilla or Jira CSV files in place of the GitHub URL.
Currently only GitHub issue reports can be downloaded automatically from the source repository based on the URL.
Jira and Bugzilla issues require CSV files that have been cleaned of extra columns.
Examples of acceptable files are located in the exampleinput folder of the repository.

This mode saves an issue snapshot of the target project to the database by default, 
if the project is not yet in the database and the issues are collected from GitHub. 
On future runs, the snapshot data for the project is used automatically.
If you want to overwrite snapshots in the database, use the ```-odb``` option.
If you do not want to use the database at all use the ```-ndb``` option.

### Batch analysis mode

This analysis mode allows analyzing several projects in a single run. 
This mode is used when option ```-bcf``` with a batch configuration json file path is applied.

For example ```-bcf batchconfig.json -fde -fc -ms ll --evaluate --solver ls```.

This mode acts like the single project analysis mode, except it also produces a CSV report of the analysis results.

The batch analysis mode configuration JSON file looks like this:
```
{
"dataSources": [
   {"type": "github", "location": "https://github.com/novuhq/novu"},
   {"type": "bugzilla", "location": "./Eclipse-jdt 2.0.csv"},
   {"type": "jira", "location": "./ONOS-1.10.csv"}
]}
```
### Snapshot analysis mode

This analysis mode allows for performing a single project analysis using single snapshot data 
identified by the snapshot name. This mode is used when option ```-sn``` is applied with an existing snapshot name.

For example ```java -jar strait.jar -sn https://github.com/stretchr/testify -e -fde -fc -fdu -ft 2018-01-01T00:00:00 2021-01-01T00:00:00```.

This mode is very much like the single project analysis mode. 
It is mainly useful for performing analyses with snapshots with custom names.
In this STRAIT version these names can be provided by modifying the database. 
By default, the project URL is used as the snapshot name.

### Other modes

In addition to the previously mentioned modes, certain other informative modes are also available.
You can list all snapshots in the database, as well as list all snapshots for a certain URL. 
Options for these are available in the options table.

# Docker

Docker Compose runs STRAIT, Derby, and the neural API in separate containers.
Use JDK 21 and Maven on the host to build the STRAIT JAR, and make sure
Docker is running. The Java image includes R 4.6.1 and the required R
packages. Compose supplies Derby and the Python API.

Before starting a GitHub analysis, create
`git_hub_authentication_file.properties` in the repository root and set its
`token` property to your GitHub token. For the default batch, review
[batchConfig.json](batchConfig.json) and select the projects to analyze.

From the repository root, build the JAR and run the default batch:

```bash
mvn -DskipTests package
docker compose up --build
```

The default command runs with `-e -fde -fc -fdu` and enables neural
prediction. STRAIT writes one HTML report per project under `output/` and
writes `batchAnalysisReport.csv` in the repository root for a batch run.

STRAIT calls `http://neural-api:8000` on the Compose network. The web
application is available at [http://127.0.0.1:8000/](http://127.0.0.1:8000/).
Compose supplies the Derby connection through `STRAIT_DB_URL`. Cached issue
snapshots are stored in the `strait-neural_db_data` volume.

### One-off analyses

After building the JAR, start Derby and the API in the background. Run the
default batch as a one-off job:

```bash
docker compose up -d --build --wait derby-db neural-api
docker compose run --rm --build --no-deps java-app
```

For a single project, use this command in place of the batch job. This
example fits the Goel–Okumoto SRGM and requests neural evaluation and a
30-day forecast for Click:

```bash
docker compose run --rm --build --no-deps java-app \
  java -jar /app.jar -url https://github.com/pallets/click \
  -e -fde -fc -fdu -ms go \
  --neuralApiUrl http://neural-api:8000 --neuralHorizon 30 --neuralTimeout 120
```

The command uses the API default, the anchored LSTM.

#### Running the Transformer

With Derby and the API running, use this command to select the Transformer:

```bash
docker compose run --rm --build --no-deps java-app \
  java -jar /app.jar -url https://github.com/pallets/click \
  -e -fde -fc -fdu -ms go \
  --neuralApiUrl http://neural-api:8000 \
  --neuralModel universal_transformer_anchored \
  --neuralHorizon 30 --neuralTimeout 120
```

Both commands write to `output/click.html`.

### API and configuration

The root [Dockerfile](Dockerfile) defines the `strait` and `neural-api`
build targets. See the [API README](api/README.md) for standalone API and
web app setup. To rebuild and restart just the API:

```bash
docker compose up -d --build --wait neural-api
```

Set `STRAIT_NEURAL_API_PORT` to change the host port (default 8000).
The default Compose batch uses `STRAIT_NEURAL_HORIZON` for the forecast
length (default 30 days) and `STRAIT_NEURAL_TIMEOUT` for the request
timeout (default 120 seconds).

## Neural integration

Pass `--neuralApiUrl` with the base URL of the prediction service to enable
the neural phases in an analysis. The Compose batch command already sets
this option. Use `--neuralHorizon` for the forecast length (1–90 days,
default 30) and `--neuralTimeout` for the timeout per request (default 120
seconds). Use `--neuralModel` with an API model ID to select the neural model.
Omit it to use the API default, the anchored LSTM.

### TBF for neural models
STRAIT always calculates the neural time-between-failures features in hours to match the inputs used during model training. The -tb option still controls the time unit for the classical analysis. When uploading a CSV directly to the prediction API, supply the time gaps in hours.

### Testing the neural integration

From the repository root, run the focused Java tests:

```bash
mvn -Dtest=IssueFeatureExtractorTest,NeuralFeatureExtractionTest,HttpNeuralPredictionClientTest,NeuralForecastReportTest,BatchNeuralPredictionTest,BatchReportOutputTest \
  -Dsurefire.failIfNoSpecifiedTests=false test
```

These tests cover feature extraction, model selection, HTTP requests and
failures, and report generation for individual snapshots and batches.
The HTTP tests use Mockito and a loopback server. Docker, a running
prediction API, and a GitHub token are not required.

# Table - options

This table lists some of the available STRAIT options. 
A more comprehensive list can be seen with the Help command.

| Short option |     Long option      |               Arguments               |
|:------------:|:--------------------:|:-------------------------------------:|
|     -h       |       --help         |                  -                    |
|     -url     |          -           |           [Repository URL]            |
|     -asl     |  --allSnapshotsList  |                   -                   |
|     -sn      |    --snapshotName    |                   -                   |
|     -cf      |          -           |         [Path to config file]         |
|     -sl      |   --snapshotsList    |                   -                   |
|      -e      |      --evaluate      |          [Output file name]           |
|      -p      |      --predict       | [Number of time units for prediction] |
|     -fl      |    --filterLabel     |             [Label names]             |
|     -fc      |    --filterClosed    |                   -                   |
|     -ft      |     --filterTime     |              [From] [To]              |
|     -fde     |   --filterDefects    |                   -                   |
|     -fdu     | --filterDuplications |                   -                   |
|     -ms      |       --models       |               [Models]                |
|     -nm      |    --neuralModel     |            [API model ID]             |
|     -pt      |  --periodOfTesting   |      [Testing period time unit]       |
|     -tb      |  --timBetweenIssues  |          [Time unit for TBF]          |
|     -gm      |   --graphMultiple    |                   -                   |
|     -so      |       --solver       |               [Solver]                |
|     -out     |          -           |             [Output type]             |

# Table - models

To use specific models in the analysis, provide their options as arguments to the \-ms option.
The table below lists the available model options.
Specify one or more of these values after \-ms to select which models to apply.
Multiple model options can be given, separated by spaces.

| Option |         Model         |
|:------:|:---------------------:|
|   em   |      Empty model      |
|   du   |         Duane         |
|   go   |     Goel Okumoto      |
|  gos   | Goel Okumoto S-Shaped |
|   hd   |    Hossain Dahiya     |
|   jw   |     Jinyong Wang      |
|   li   |          Li           |
|   ll   |     Log Logistic      |
|   mo   |     Musa Okumoto      |
|   go   |     Goel Okumoto      |
|  pnz   |  Pham Nordmann Zhang  |
|   pz   |      Pham Zhang       |
|   wa   |         Wang          |
|   we   |        Weibull        |
|   ye   |  Yamada Exponential   |
|   yr   |    Yamada Raleigh     |

Example usage of the model options, which will run the last 2 models in the list:

```java -jar strait.jar -url https://github.com/stretchr/testify -e -fde -fc -fdu -ms ye yr```

### Neural models

The prediction API includes two trained models. Both support
retrospective evaluation and forecasting of daily failure report counts.

| Model | API model ID |
| --- | --- |
| Anchored LSTM | `universal_lstm_anchored` |
| Anchored Transformer | `universal_transformer_anchored` |

