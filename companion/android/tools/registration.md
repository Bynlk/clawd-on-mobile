# 0.25 固定参考点复核

按 README 中的命令复跑。此表记录一次离线采样。source 是逆推到原图的参考点，k 是源图到单元的倍率，translate 是平移量，anchor 是最终单元中的水平锚点与基线，坐标单位为像素。error_dp 依次对应 32、64、96、128 dp。

```text
clawd/idle source=(288.0000,537.6000) k=0.3956989 translate=(-12.8172,-27.2602) anchor=(101.1441,185.4675) residual_px=0.0000 all_alpha_px=0.0000 error_dp=0.51369,0.07290,0.44079,0.14580
clawd/thinking source=(288.0000,537.6000) k=0.3956989 translate=(-12.8172,-27.2602) anchor=(101.1441,185.4675) residual_px=0.0172 all_alpha_px=0.0172 error_dp=0.52050,0.08643,0.46112,0.17286
clawd/working source=(288.0000,537.6000) k=0.3956989 translate=(-12.8172,-27.2602) anchor=(101.1441,185.4675) residual_px=0.0062 all_alpha_px=0.0062 error_dp=0.51615,0.07779,0.44814,0.15558
clawd/juggling source=(288.0000,537.6000) k=0.3956989 translate=(-12.8172,-27.2602) anchor=(101.1441,185.4675) residual_px=0.0042 all_alpha_px=0.0042 error_dp=0.51535,0.07621,0.44575,0.15241
clawd/sweeping source=(288.0000,537.6000) k=0.3956989 translate=(-12.8172,-27.2602) anchor=(101.1441,185.4675) residual_px=0.0215 all_alpha_px=0.0215 error_dp=0.52219,0.08979,0.46618,0.17958
clawd/carrying source=(288.0000,537.6000) k=0.3956989 translate=(-12.8172,-27.2602) anchor=(101.1441,185.4675) residual_px=0.0000 all_alpha_px=0.0000 error_dp=0.51369,0.07290,0.44079,0.14580
clawd/notification source=(288.0000,537.6000) k=0.3956989 translate=(-12.8172,-27.2602) anchor=(101.1441,185.4675) residual_px=0.0085 all_alpha_px=0.0085 error_dp=0.51707,0.07961,0.45088,0.15923
clawd/error source=(288.0000,537.6000) k=0.3956989 translate=(-12.8172,-27.2602) anchor=(101.1441,185.4675) residual_px=0.0000 all_alpha_px=0.0000 error_dp=0.51369,0.07290,0.44079,0.14580
clawd/attention source=(288.0000,537.6000) k=0.3956989 translate=(-12.8172,-27.2602) anchor=(101.1441,185.4675) residual_px=0.0000 all_alpha_px=0.0000 error_dp=0.51369,0.07290,0.44079,0.14580
calico/idle source=(296.4659,430.5717) k=0.2474091 translate=(26.4243,39.5021) anchor=(99.7727,146.0295) residual_px=0.0000 all_alpha_px=0.0000 error_dp=0.12409,0.24819,0.37228,0.42477
calico/thinking source=(177.5000,171.4370) k=0.4745970 translate=(15.5317,64.6660) anchor=(99.7727,146.0295) residual_px=0.0000 all_alpha_px=0.0000 error_dp=0.12409,0.24819,0.37228,0.42477
calico/working source=(134.9841,166.6931) k=0.6333907 translate=(14.2750,40.4476) anchor=(99.7727,146.0295) residual_px=0.0000 all_alpha_px=0.0000 error_dp=0.12409,0.24819,0.37228,0.42477
calico/juggling source=(133.0000,166.6931) k=0.6333907 translate=(15.5317,40.4476) anchor=(99.7727,146.0295) residual_px=0.0000 all_alpha_px=0.0000 error_dp=0.12409,0.24819,0.37228,0.42477
calico/sweeping source=(143.1587,173.8095) k=0.6597820 translate=(5.3191,31.3531) anchor=(99.7727,146.0295) residual_px=0.0000 all_alpha_px=0.0000 error_dp=0.12409,0.24819,0.37228,0.42477
calico/carrying source=(146.6054,175.6689) k=0.7389558 translate=(-8.5622,16.2179) anchor=(99.7727,146.0295) residual_px=0.0000 all_alpha_px=0.0000 error_dp=0.12409,0.24819,0.37228,0.42477
calico/notification source=(125.9972,170.0000) k=0.5383821 translate=(31.9381,54.5045) anchor=(99.7727,146.0295) residual_px=0.0000 all_alpha_px=0.0000 error_dp=0.12409,0.24819,0.37228,0.42477
calico/error source=(133.0000,174.4444) k=0.6597820 translate=(12.0217,30.9342) anchor=(99.7727,146.0295) residual_px=0.0000 all_alpha_px=0.0000 error_dp=0.12409,0.24819,0.37228,0.42477
calico/attention source=(170.4387,165.2584) k=0.4745970 translate=(18.8830,67.5984) anchor=(99.7727,146.0295) residual_px=0.0000 all_alpha_px=0.0000 error_dp=0.12409,0.24819,0.37228,0.42477
cloudling/idle source=(288.0000,366.5455) k=0.5242165 translate=(-56.8091,-54.9744) anchor=(94.1652,137.1748) residual_px=0.0000 all_alpha_px=0.0000 error_dp=0.19808,0.39616,0.27235,0.07427
cloudling/thinking source=(288.0000,366.5455) k=0.5242165 translate=(-56.8091,-54.9744) anchor=(94.1652,137.1748) residual_px=0.0000 all_alpha_px=0.0000 error_dp=0.19808,0.39616,0.27235,0.07427
cloudling/working source=(288.0000,366.5455) k=0.5242165 translate=(-56.8091,-54.9744) anchor=(94.1652,137.1748) residual_px=0.0000 all_alpha_px=0.0000 error_dp=0.19808,0.39616,0.27235,0.07427
cloudling/juggling source=(288.0000,366.5455) k=0.5242165 translate=(-56.8091,-54.9744) anchor=(94.1652,137.1748) residual_px=0.0000 all_alpha_px=0.0000 error_dp=0.19808,0.39616,0.27235,0.07427
cloudling/sweeping source=(288.0000,366.5455) k=0.5242165 translate=(-56.8091,-54.9744) anchor=(94.1652,137.1748) residual_px=0.0000 all_alpha_px=0.0000 error_dp=0.19808,0.39616,0.27235,0.07427
cloudling/carrying source=(288.0000,366.5455) k=0.5242165 translate=(-56.8091,-54.9744) anchor=(94.1652,137.1748) residual_px=0.0000 all_alpha_px=0.0000 error_dp=0.19808,0.39616,0.27235,0.07427
cloudling/notification source=(288.0000,366.5455) k=0.5242165 translate=(-56.8091,-54.9744) anchor=(94.1652,137.1748) residual_px=0.0000 all_alpha_px=0.0000 error_dp=0.19808,0.39616,0.27235,0.07427
cloudling/error source=(288.0000,366.5455) k=0.5242165 translate=(-56.8091,-54.9744) anchor=(94.1652,137.1748) residual_px=0.0000 all_alpha_px=0.0000 error_dp=0.19808,0.39616,0.27235,0.07427
cloudling/attention source=(288.0000,366.5455) k=0.5242165 translate=(-56.8091,-54.9744) anchor=(94.1652,137.1748) residual_px=0.0000 all_alpha_px=0.0000 error_dp=0.19808,0.39616,0.27235,0.07427
```
