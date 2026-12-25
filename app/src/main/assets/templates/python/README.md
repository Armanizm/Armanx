# {{APP_NAME}}

برنامهٔ خط فرمان کوچک با پایتون ۳. ساخته‌شده با قالب آمادهٔ آرمانکس.

## اجرا

```sh
python3 main.py
python3 main.py مریم -n 3
python3 main.py --help
```

اگر python3 نصب نیست: `apt-get install -y python3`. در آرمانکس «اجرای سریع» (منوی پوشهٔ پروژه در «فایل‌ها») برنامه را در یک زبانهٔ ترمینال اجرا می‌کند.

## آزمون

```sh
python3 -m unittest -v
```

## وابستگی‌ها

بسته‌ها را در `requirements.txt` بنویسید و در یک محیط مجازی نصب کنید:

```sh
apt-get install -y python3-venv
python3 -m venv .venv && . .venv/bin/activate
pip install -r requirements.txt
```
