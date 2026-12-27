`core/src/test/resources/hbp-golden.bin.gz` is output of brlaser 6.2.8 (commit edf2770), used to check that the Kotlin port writes the same bytes. To regenerate it:

    git clone https://github.com/Owl-Maintain/brlaser
    g++ -I brlaser/src golden.cc brlaser/src/job.cc brlaser/src/line.cc -o golden
    ./golden hbp-golden.bin && gzip -9n hbp-golden.bin
